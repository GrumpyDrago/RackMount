package dev.rackmount.world;

import dev.rackmount.config.RackmountConfig;
import dev.rackmount.content.block.ControllerBlock;
import dev.rackmount.content.block.ControllerStatus;
import dev.rackmount.content.block.NetworkBlock;
import dev.rackmount.content.block.RackStatus;
import dev.rackmount.content.blockentity.MachineStatus;
import dev.rackmount.content.blockentity.RackBlockEntity;
import dev.rackmount.content.blockentity.UpsRackBlockEntity;
import dev.rackmount.core.network.NetworkIndex;

import dev.rackmount.core.network.NodeKind;
import dev.rackmount.core.network.PortBudget;
import dev.rackmount.core.network.RebuildScheduler;
import dev.rackmount.core.network.Topology;
import dev.rackmount.core.power.NetworkPower;
import dev.rackmount.core.power.PowerAllocator;
import dev.rackmount.core.power.PowerLink;
import dev.rackmount.core.power.PowerSnapshot;
import dev.rackmount.core.processing.MachineLink;
import dev.rackmount.core.processing.Machines;
import dev.rackmount.core.runtime.NetworkHost;
import dev.rackmount.core.runtime.TickWindow;

import com.mojang.logging.LogUtils;
import dev.rackmount.content.blockentity.AccessPointRackBlockEntity;
import dev.rackmount.content.blockentity.SecurityRackBlockEntity;
import dev.rackmount.core.security.Permission;
import dev.rackmount.core.security.SecurityPolicy;
import dev.rackmount.storage.ChemicalKey;
import dev.rackmount.storage.FluidKey;
import java.util.UUID;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.slf4j.Logger;

/**
 * The networks of one level (DESIGN.md §4). Main thread only: every entry point checks it
 * (CLAUDE.md rule 1).
 *
 * <p>Block changes and chunk loads/unloads mark positions dirty; once per server tick the debounced
 * batch is rebuilt with one flood fill per affected component. Each online network runs on a network
 * thread (DESIGN.md §14.2); this class feeds it topology, power settings and Controller energy, and
 * shows its published power state on the blocks.
 */
public final class NetworkManager {

    /** One flood fill, for tests and diagnostics. */
    public record RebuildRecord(long gameTime, BlockPos origin, int size, Topology.Status status) {
    }

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int LOG_SIZE = 256;
    private static final Map<ServerLevel, NetworkManager> MANAGERS = new IdentityHashMap<>();

    private final ServerLevel level;
    private final WorldGraphView view;
    private final NetworkIndex<BlockPos> index = new NetworkIndex<>();
    private final Map<Long, Set<BlockPos>> nodesByChunk = new HashMap<>();
    private final Deque<RebuildRecord> log = new ArrayDeque<>();
    /** A running network (DESIGN.md §14.2), by controller position. Survives rebuilds while the controller stays online. */
    static final class Running {
        final BlockPos controller;
        final NetworkKey key;
        final NetworkHost<RackNetwork> host;
        /** Energy in, power snapshots out (lock-free). */
        final PowerLink<BlockPos> link;
        Topology<BlockPos> topology;
        PortBudget.Allocation<BlockPos> ports;
        /** Energy ever sent; minus the snapshot's {@code received} it is what is still in flight. */
        long sentEnergy;
        long shownVersion = -1;
        boolean powerDirty;
        boolean statusDirty = true;
        /** Storage Servers in its racks, mounted in the network (DESIGN.md §8.2). */
        final StorageMounts storage = new StorageMounts(this);
        /** Its open Terminals (DESIGN.md §14.4). */
        final TerminalHub terminals = new TerminalHub(this);
        /** Finished machine operations and rack views from the network thread (lock-free). */
        final MachineLink<BlockPos> machineLink;
        /** Its Machine Racks: recipes, applying operations, groups (DESIGN.md §7). */
        final MachineWork machines;
        /** Its Interface Adapters: import buffers and exports (DESIGN.md §14.3). */
        final InterfaceWork interfaces = new InterfaceWork(this);
        /** Its patterns and crafting jobs (DESIGN.md §9). */
        final CraftingWork crafting = new CraftingWork(this);
        /** Main-thread time spent on it per tick (the profiler). */
        final TickWindow mainTimes = new TickWindow();

        Running(BlockPos controller, NetworkKey key, NetworkHost<RackNetwork> host,
                PowerLink<BlockPos> link, MachineLink<BlockPos> machineLink) {
            this.controller = controller;
            this.key = key;
            this.host = host;
            this.link = link;
            this.machineLink = machineLink;
            this.machines = new MachineWork(this, machineLink);
        }
    }

    private final Map<BlockPos, Running> running = new HashMap<>();
    /** Access rules per network id; cleared on every rebuild and security change. */
    private final Map<Long, SecurityPolicy> policies = new HashMap<>();
    private RebuildScheduler<BlockPos> scheduler;
    private long floodFills;

    private NetworkManager(ServerLevel level) {
        this.level = level;
        this.view = new WorldGraphView(level);
    }

    public static NetworkManager get(ServerLevel level) {
        requireMainThread(level);
        return MANAGERS.computeIfAbsent(level, NetworkManager::new);
    }

    public static Collection<NetworkManager> all() {
        return List.copyOf(MANAGERS.values());
    }

    /** Level unloading: stop its networks (they hand their storage back) and forget them. */
    static void forget(ServerLevel level) {
        NetworkManager m = MANAGERS.remove(level);
        if (m != null) {
            RuntimeService service = RuntimeService.current(level.getServer());
            if (service != null) {
                m.running.values().forEach(r -> {
                    r.terminals.closeAll();
                    r.crafting.stopped(level);
                    service.stopNetwork(r.host); // the level is unloading: leave its blocks alone
                });
            }
            m.running.clear();
            m.index.clear();
        }
    }

    static void forgetAll() {
        MANAGERS.clear();
    }

    // ---- triggers (DESIGN.md §4: place, remove, chunk load/unload, color change) ---------------

    public void markDirty(BlockPos pos) {
        requireMainThread(level);
        scheduler().request(pos.immutable(), level.getGameTime());
    }

    void chunkUnloaded(ChunkPos chunk) {
        Set<BlockPos> nodes = nodesByChunk.get(chunk.toLong());
        if (nodes != null) {
            for (BlockPos pos : List.copyOf(nodes)) {
                markDirty(pos);
            }
        }
    }

    void chunkLoaded(LevelChunk chunk) {
        LevelChunkSection[] sections = chunk.getSections();
        int baseX = chunk.getPos().getMinBlockX();
        int baseZ = chunk.getPos().getMinBlockZ();
        for (int i = 0; i < sections.length; i++) {
            LevelChunkSection section = sections[i];
            if (section == null || section.hasOnlyAir()
                    || !section.maybeHas(s -> s.getBlock() instanceof NetworkBlock)) {
                continue;
            }
            int baseY = chunk.getSectionYFromSectionIndex(i) << 4;
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        if (section.getBlockState(x, y, z).getBlock() instanceof NetworkBlock) {
                            markDirty(new BlockPos(baseX + x, baseY + y, baseZ + z));
                        }
                    }
                }
            }
        }
    }

    // ---- per tick ------------------------------------------------------------------------------

    void tick(RuntimeService service) {
        requireMainThread(level);
        if (scheduler != null && scheduler.hasPending()) {
            rebuild(service);
        }
        long now = level.getGameTime();
        for (Running r : running.values()) {
            long start = System.nanoTime();
            if (r.powerDirty) {
                configure(service, r);
            }
            service.tick(r.host, now);
            r.storage.tick(level, service);
            r.terminals.tick(this, service, now);
            r.machines.tick(level, service, now);
            r.interfaces.tick(level, service, now);
            r.crafting.tick(level, service, now);
            showPower(r);
            r.mainTimes.record(System.nanoTime() - start);
        }
    }

    private void rebuild(RuntimeService service) {
        Set<BlockPos> due = scheduler.poll(level.getGameTime());
        if (due.isEmpty()) {
            return;
        }
        policies.clear();
        NetworkIndex.Result<BlockPos> result = index.rebuild(due, view, RackmountConfig.MAX_NETWORK_BLOCKS.get(),
                this::unauthorized);
        for (BlockPos pos : result.excluded()) {
            setRackStatus(pos, RackStatus.OFFLINE); // "stays disconnected" (DESIGN.md §10)
        }
        floodFills += result.floodFills();
        for (NetworkIndex.Network<BlockPos> old : result.removed()) {
            for (BlockPos pos : old.topology().nodes()) {
                Set<BlockPos> inChunk = nodesByChunk.get(ChunkPos.asLong(pos));
                if (inChunk != null && inChunk.remove(pos) && inChunk.isEmpty()) {
                    nodesByChunk.remove(ChunkPos.asLong(pos));
                }
            }
        }
        for (NetworkIndex.Network<BlockPos> network : result.added()) {
            Topology<BlockPos> t = network.topology();
            for (BlockPos pos : t.nodes()) {
                nodesByChunk.computeIfAbsent(ChunkPos.asLong(pos), k -> new HashSet<>()).add(pos);
            }
            BlockPos origin = t.nodes().iterator().next();
            log.addLast(new RebuildRecord(level.getGameTime(), origin, t.size(), t.status()));
            if (log.size() > LOG_SIZE) {
                log.removeFirst();
            }
            if (t.status() != Topology.Status.ONLINE) {
                showInert(t);
            }
        }
        syncRunning(service, result);
    }

    /**
     * Starts a network thread for each controller that is now online, keeps the one of a controller
     * that stays online (its storage and energy survive the rebuild), and stops those whose
     * controller is no longer online (inert networks run nothing, DESIGN.md §4).
     */
    private void syncRunning(RuntimeService service, NetworkIndex.Result<BlockPos> result) {
        Set<BlockPos> online = new HashSet<>();
        for (NetworkIndex.Network<BlockPos> n : index.networks()) {
            if (n.topology().status() == Topology.Status.ONLINE) {
                online.add(n.topology().controllers().get(0));
            }
        }
        var it = running.entrySet().iterator();
        while (it.hasNext()) {
            Running r = it.next().getValue();
            if (!online.contains(r.controller)) {
                stop(service, r);
                it.remove();
            }
        }
        for (NetworkIndex.Network<BlockPos> n : result.added()) {
            Topology<BlockPos> t = n.topology();
            if (t.status() != Topology.Status.ONLINE) {
                continue;
            }
            BlockPos controller = t.controllers().get(0);
            Running r = running.get(controller);
            if (r == null) {
                PowerSetup setup = powerSetup(t);
                PowerLink<BlockPos> link = new PowerLink<>();
                MachineLink<BlockPos> machineLink = new MachineLink<>();
                NetworkKey key = new NetworkKey(level.dimension(), controller);
                r = new Running(controller, key, service.startNetwork(t, level.getGameTime(), key, setup.config(), link,
                        machineLink), link, machineLink);
                r.topology = t;
                r.ports = setup.ports();
                running.put(controller, r);
                configureMachines(service, r);
            } else {
                service.updateTopology(r.host, t);
                r.topology = t;
                r.powerDirty = true;
                r.storage.dirty = true;
                r.machines.topologyChanged = true;
                r.interfaces.topologyChanged = true;
                r.crafting.dirty = true;
            }
            r.statusDirty = true;
        }
    }

    /**
     * Stops a network: closes its terminals, then the network hands back its storage and takes the
     * energy still in its inbox before reporting what it has.
     */
    private void stop(RuntimeService service, Running r) {
        r.terminals.closeAll();
        r.crafting.stopped(level);
        StorageMounts.showOffline(level, r.topology);
        MachineWork.showOffline(level, r.topology.positions(NodeKind.RACK));
        service.stopNetwork(r.host);
    }

    // ---- power (DESIGN.md §5, §6) ---------------------------------------------------------------

    /** What the main thread knows about a network's power: ports, capacity, draws. */
    private record PowerSetup(NetworkPower.Config<BlockPos> config, PortBudget.Allocation<BlockPos> ports) {
    }

    private PowerSetup powerSetup(Topology<BlockPos> t) {
        List<RackBlockEntity> racks = new ArrayList<>();
        List<PortBudget.Consumer<BlockPos>> portUsers = new ArrayList<>();
        long capacity = RackmountConfig.CONTROLLER_BUFFER.get();
        for (BlockPos pos : t.positions(NodeKind.RACK)) {
            BlockEntity be = LoadedBlocks.blockEntity(level, pos); // never loads a chunk (§4)
            if (be instanceof RackBlockEntity rack) {
                racks.add(rack);
                portUsers.add(new PortBudget.Consumer<>(pos, rack.ports(), rack.priority(), rack.addedAt()));
            } else if (be instanceof UpsRackBlockEntity ups) {
                capacity += ups.capacity();
            }
        }
        int switches = t.count(NodeKind.SWITCH_RACK);
        PortBudget.Allocation<BlockPos> ports = PortBudget.allocate(RackmountConfig.ports(), switches, portUsers);
        List<PowerAllocator.Consumer<BlockPos>> loads = new ArrayList<>();
        for (RackBlockEntity rack : racks) {
            BlockPos pos = rack.getBlockPos();
            if (ports.isEnabled(pos)) {
                loads.add(new PowerAllocator.Consumer<>(pos, rack.draw(), rack.priority(), rack.critical(), rack.addedAt()));
            }
        }
        long infrastructure = RackmountConfig.CONTROLLER_IDLE.get() + switches * RackmountConfig.SWITCH_RACK_IDLE.get();
        return new PowerSetup(new NetworkPower.Config<>(capacity, infrastructure, loads,
                RackmountConfig.RESTART_DELAY_TICKS.get(), RackmountConfig.POWER_AVERAGE_TICKS.get()), ports);
    }

    private void configure(RuntimeService service, Running r) {
        PowerSetup setup = powerSetup(r.topology);
        r.ports = setup.ports();
        service.configurePower(r.host, setup.config());
        configureMachines(service, r);
        r.powerDirty = false;
        r.statusDirty = true;
    }

    private static void configureMachines(RuntimeService service, Running r) {
        service.configureMachines(r.host, new Machines.Settings(RackmountConfig.SLEEP_AFTER_TICKS.get(),
                RackmountConfig.SLEEP_IDLE_FRACTION.get(), RackmountConfig.WAKE_TICKS.get(),
                RackmountConfig.SPEED_MULTIPLIER.get()), RackmountConfig.MACHINE_STATUS_TICKS.get());
        r.machines.topologyChanged = true; // idle draws may have changed: tell the network again
    }

    /** The config changed: every running network recomputes its power, ports and machine settings. Returns how many. */
    int configChanged() {
        requireMainThread(level);
        for (Running r : running.values()) {
            r.powerDirty = true;
        }
        return running.size();
    }

    /** A Machine Rack's slots or settings changed: look at its recipe again next tick. */
    public void markMachineDirty(BlockPos pos) {
        requireMainThread(level);
        Running r = runningAt(pos);
        if (r != null) {
            r.machines.markDirty(pos);
        }
    }

    /** A Machine Rack was broken: it leaves its group and its network forgets it now. */
    public void machineRemoved(BlockPos pos, Map<FluidKey, Long> fluids, Map<ChemicalKey, Long> tank) {
        requireMainThread(level);
        storeOrLose(pos, Transit.ofFluids(fluids, tank), "Machine Rack");
        NetworkIndex.Network<BlockPos> n = index.networkAt(pos);
        if (n != null && !n.topology().controllers().isEmpty()) {
            NetworkKey key = new NetworkKey(level.dimension(), n.topology().controllers().get(0));
            MachineGroups.get(level.getServer()).removeMember(key, pos.immutable());
        }
        Running r = runningAt(pos);
        RuntimeService service = RuntimeService.current(level.getServer());
        if (r != null && service != null) {
            r.machines.removed(level, pos.immutable(), service);
        }
    }

    // ---- security (DESIGN.md §10) ---------------------------------------------------------------

    /**
     * Whether {@code player} may do {@code permission} on the network at {@code pos}. Blocks that are
     * not part of a network have no rules. Server side only; clients only display.
     */
    public boolean allows(ServerPlayer player, BlockPos pos, Permission permission) {
        requireMainThread(level);
        if (RackmountConfig.OPS_BYPASS_SECURITY.get() && player.hasPermissions(2)) {
            return true;
        }
        NetworkIndex.Network<BlockPos> n = index.networkAt(pos);
        return n == null || policy(n).allows(player.getUUID(), teams(player.getUUID()), permission);
    }

    /** The team keys of {@code player} (Phase 21); asked at each check, so team changes count at once. */
    private Set<String> teams(UUID player) {
        return dev.rackmount.security.Teams.keysOf(level.getServer(), player);
    }

    /** Like {@link #allows}, but tells the player what is missing. Returns true if denied. */
    public boolean denied(ServerPlayer player, BlockPos pos, Permission permission) {
        if (allows(player, pos, permission)) {
            return false;
        }
        player.displayClientMessage(net.minecraft.network.chat.Component.translatable("message.rackmount.security.denied",
                net.minecraft.network.chat.Component.translatable("permission.rackmount." + permission.name().toLowerCase(java.util.Locale.ROOT))),
                true);
        return true;
    }

    /** The network's access rules (open if it has no Security Rack). */
    public SecurityPolicy policyAt(BlockPos pos) {
        requireMainThread(level);
        NetworkIndex.Network<BlockPos> n = index.networkAt(pos);
        return n == null ? SecurityPolicy.OPEN : policy(n);
    }

    /** Whether {@code pos} is a network block left out because its placer may not build there. */
    public boolean isUnauthorized(BlockPos pos) {
        requireMainThread(level);
        return index.isExcluded(pos);
    }

    private SecurityPolicy policy(NetworkIndex.Network<BlockPos> n) {
        return policies.computeIfAbsent(n.id(), id -> ruler(n.topology()).map(Ruler::policy).orElse(SecurityPolicy.OPEN));
    }

    /** The Security Rack that rules a component and its rules. */
    private record Ruler(BlockPos rack, SecurityPolicy policy) {
    }

    /**
     * Who rules a component (DESIGN.md §10): the oldest Security Rack (ties by position) among the
     * loaded ones in it and the one its Controller remembers ({@link SecurityMemory}). A network's
     * Security Rack keeps ruling it until the rack is broken: while its chunk is unloaded (a rack in
     * an unloaded chunk is absent, §4) by its remembered rules, and while it is cut off by its
     * current ones. Only a rack found gone (its chunk loaded) is forgotten.
     */
    private Optional<Ruler> ruler(Topology<BlockPos> t) {
        SecurityRackBlockEntity best = null;
        for (BlockPos pos : t.positions(NodeKind.RACK)) {
            if (LoadedBlocks.blockEntity(level, pos) instanceof SecurityRackBlockEntity rack
                    && (best == null || older(rack.addedAt(), pos, best.addedAt(), best.getBlockPos()))) {
                best = rack;
            }
        }
        SecurityMemory memory = SecurityMemory.get(level);
        SecurityMemory.Entry away = null; // a remembered rack in an unloaded chunk
        for (BlockPos controller : t.controllers()) {
            SecurityMemory.Entry e = memory.get(controller).orElse(null);
            if (e == null) {
                continue;
            }
            if (!level.isLoaded(e.rack())) {
                if (away == null || older(e.addedAt(), e.rack(), away.addedAt(), away.rack())) {
                    away = e;
                }
            } else if (LoadedBlocks.blockEntity(level, e.rack()) instanceof SecurityRackBlockEntity rack
                    && rack.addedAt() == e.addedAt()) {
                if (best == null || older(rack.addedAt(), rack.getBlockPos(), best.addedAt(), best.getBlockPos())) {
                    best = rack; // still there but cut off: it still rules, with its current cards
                }
            } else {
                memory.forget(controller); // broken (or replaced by another rack)
            }
        }
        if (away != null && (best == null || older(away.addedAt(), away.rack(), best.addedAt(), best.getBlockPos()))) {
            return Optional.of(new Ruler(away.rack(), away.policy()));
        }
        if (best == null) {
            return Optional.empty();
        }
        SecurityPolicy policy = best.policy();
        // Only a valid network (one Controller) remembers its ruler: two networks touching (a
        // conflict) must not leave one ruled by the other's rack once they are apart again.
        if (t.controllers().size() == 1) {
            memory.remember(t.controllers().get(0), best.getBlockPos(), best.addedAt(), policy);
        }
        return Optional.of(new Ruler(best.getBlockPos(), policy));
    }

    private static boolean older(long addedAt, BlockPos pos, long otherAddedAt, BlockPos otherPos) {
        return addedAt < otherAddedAt || (addedAt == otherAddedAt && pos.asLong() < otherPos.asLong());
    }

    /**
     * BUILD (DESIGN.md §10): the blocks of a whole component that may not join it: every Security
     * Rack but the ruling one, and blocks whose recorded placer lacks BUILD. Blocks without a placer
     * are authorized.
     */
    private Set<BlockPos> unauthorized(Topology<BlockPos> component) {
        Optional<Ruler> found = ruler(component);
        if (found.isEmpty()) {
            return Set.of();
        }
        BlockPos ruler = found.get().rack();
        SecurityPolicy policy = found.get().policy();
        Placers placers = Placers.get(level);
        Set<BlockPos> out = new HashSet<>();
        for (BlockPos pos : component.nodes()) {
            if (pos.equals(ruler)) {
                continue;
            }
            if (LoadedBlocks.blockEntity(level, pos) instanceof SecurityRackBlockEntity) {
                out.add(pos); // only one Security Rack per network
                continue;
            }
            placers.placer(pos).ifPresent(placer -> {
                if (!policy.allows(placer, teams(placer), Permission.BUILD) && !opBypass(placer)) {
                    out.add(pos);
                }
            });
        }
        return out;
    }

    private boolean opBypass(UUID player) {
        if (!RackmountConfig.OPS_BYPASS_SECURITY.get()) {
            return false;
        }
        var server = level.getServer();
        return server.getProfileCache() != null && server.getProfileCache().get(player)
                .map(profile -> server.getPlayerList().isOp(profile)).orElse(false);
    }

    /**
     * Team membership may have changed (Phase 21, {@link dev.rackmount.security.TeamWatch}): every
     * network whose rules name a team whose members differ from {@code previous} is judged again
     * (BUILD of blocks already placed). Fills {@code current} with the members of the teams seen.
     * Permission checks need no re-judging: they ask for teams each time.
     */
    public void recheckTeams(java.util.Map<String, Set<UUID>> previous, java.util.Map<String, Set<UUID>> current) {
        requireMainThread(level);
        for (NetworkIndex.Network<BlockPos> n : List.copyOf(index.networks())) {
            SecurityPolicy policy = policy(n);
            boolean changed = false;
            for (String team : policy.teamGrants().keySet()) {
                Set<UUID> members = current.computeIfAbsent(team,
                        key -> dev.rackmount.security.Teams.members(level.getServer(), key));
                Set<UUID> before = previous.get(team);
                if (before != null && !before.equals(members)) {
                    changed = true;
                }
            }
            if (changed) {
                policies.remove(n.id());
                markDirty(n.topology().nodes().iterator().next());
            }
        }
    }

    /**
     * A Security Rack's owner or cards changed: rules and BUILD are judged again, also for the
     * networks it rules while cut off, whose remembered rules are updated at once (so they never
     * keep a revoked card for when the rack's chunk unloads).
     */
    public void securityChanged(BlockPos pos) {
        requireMainThread(level);
        policies.clear();
        markDirty(pos);
        SecurityMemory memory = SecurityMemory.get(level);
        for (BlockPos controller : memory.controllersRuledBy(pos)) {
            SecurityMemory.Entry e = memory.get(controller).orElseThrow();
            if (LoadedBlocks.blockEntity(level, pos) instanceof SecurityRackBlockEntity rack && rack.addedAt() == e.addedAt()) {
                memory.remember(controller, pos, e.addedAt(), rack.policy());
            }
            markDirty(controller);
        }
    }

    /** A Security Rack was broken: the networks that remember it forget it and are judged again. */
    public void securityRackRemoved(BlockPos pos) {
        requireMainThread(level);
        policies.clear();
        SecurityMemory memory = SecurityMemory.get(level);
        for (BlockPos controller : memory.controllersRuledBy(pos)) {
            memory.forget(controller);
            markDirty(controller);
        }
    }

    /**
     * Records who placed a network block (BUILD), and warns a player whose block will stay
     * disconnected. Fake players are recorded as {@link Placers#FAKE_PLAYER} unless
     * {@code allowFakePlayerBuild} is on, in which case they are not recorded (authorized).
     */
    public void placedBy(BlockPos pos, net.minecraft.world.entity.Entity entity) {
        requireMainThread(level);
        if (!(entity instanceof net.minecraft.world.entity.player.Player player)) {
            return;
        }
        Placers placers = Placers.get(level);
        if (player instanceof net.neoforged.neoforge.common.util.FakePlayer) {
            if (!RackmountConfig.ALLOW_FAKE_PLAYER_BUILD.get()) {
                placers.set(pos, Placers.FAKE_PLAYER);
            }
            return;
        }
        placers.set(pos, player.getUUID());
        if (player instanceof ServerPlayer sp && !(RackmountConfig.OPS_BYPASS_SECURITY.get() && sp.hasPermissions(2))) {
            for (net.minecraft.core.Direction d : net.minecraft.core.Direction.values()) {
                NetworkIndex.Network<BlockPos> n = index.networkAt(pos.relative(d));
                if (n != null && !policy(n).allows(player.getUUID(), teams(player.getUUID()), Permission.BUILD)) {
                    sp.displayClientMessage(net.minecraft.network.chat.Component.translatable(
                            "message.rackmount.security.unauthorized_build"), true);
                    return;
                }
            }
        }
    }

    // ---- wireless (DESIGN.md §3.2) -------------------------------------------------------------------

    /**
     * Opens a Wireless Terminal session on the network of {@code controller}: the player must be in
     * range of one of its powered Access Point Racks and have VIEW. The nearest Access Point is the
     * session's anchor; the session follows the player to other Access Points and ends out of range.
     */
    public Optional<TerminalSession> openWireless(ServerPlayer player, BlockPos controller) {
        requireMainThread(level);
        Running r = running.get(controller);
        if (r == null) {
            player.displayClientMessage(net.minecraft.network.chat.Component.translatable(
                    "message.rackmount.wireless.not_running"), true);
            return Optional.empty();
        }
        Optional<BlockPos> anchor = accessPointNear(r, player);
        if (anchor.isEmpty()) {
            player.displayClientMessage(net.minecraft.network.chat.Component.translatable(
                    "message.rackmount.wireless.out_of_range"), true);
            return Optional.empty();
        }
        if (denied(player, anchor.get(), Permission.VIEW)) {
            return Optional.empty();
        }
        TerminalSession s = r.terminals.open(player, anchor.get());
        s.wireless = true;
        return Optional.of(s);
    }

    /** The nearest powered Access Point Rack of {@code r} within range of {@code player}. */
    Optional<BlockPos> accessPointNear(Running r, ServerPlayer player) {
        if (player.level() != level) {
            return Optional.empty();
        }
        double range = RackmountConfig.ACCESS_POINT_RANGE.get();
        BlockPos best = null;
        double bestDist = range * range;
        for (BlockPos pos : r.topology.positions(NodeKind.RACK)) {
            if (!(LoadedBlocks.blockEntity(level, pos) instanceof AccessPointRackBlockEntity)) {
                continue;
            }
            BlockState state = LoadedBlocks.blockState(level, pos);
            if (!state.hasProperty(RackStatus.PROPERTY) || state.getValue(RackStatus.PROPERTY) != RackStatus.ONLINE) {
                continue;
            }
            double d = player.distanceToSqr(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5);
            if (d <= bestDist) {
                bestDist = d;
                best = pos;
            }
        }
        return Optional.ofNullable(best);
    }

    /** An Interface Adapter's export settings changed ({@code pos}: its cable). */
    public void interfaceChanged(BlockPos pos) {
        requireMainThread(level);
        Running r = runningAt(pos);
        if (r != null) {
            r.interfaces.changed(pos.immutable());
        }
    }

    /**
     * An Interface Adapter was broken (its items already dropped): its buffered fluid goes back to the
     * network if it runs; fluid cannot be dropped, so otherwise it is logged as lost.
     */
    public void interfaceRemoved(BlockPos pos, net.minecraft.core.Direction face, Map<FluidKey, Long> fluids,
                                 Map<ChemicalKey, Long> chemicals) {
        requireMainThread(level);
        Transit t = Transit.ofFluids(fluids, chemicals);
        if (t.isEmpty()) {
            return;
        }
        Running r = runningAt(pos);
        RuntimeService service = RuntimeService.current(level.getServer());
        if (r == null || service == null) {
            LOGGER.warn("Interface Adapter at {} {} broken outside a running network: lost {} {}", pos, face, t.fluids(),
                    t.chemicals());
            return;
        }
        InterfaceWork.Side at = new InterfaceWork.Side(pos.immutable(), face);
        service.transfer(r.host, t::storeInto, left -> InterfaceWork.toBuffer(level, at, left),
                () -> InterfaceWork.toBuffer(level, at, t));
    }

    /**
     * What a broken rack held that cannot be dropped (chemicals, fluids): into its network's storage;
     * what does not fit, or has no running network, is logged as lost.
     */
    /**
     * Items a block put out, such as Machine Rack slots its new server does not have (DESIGN.md
     * §7.6): into the storage of the running network at {@code pos}, and what it does not take
     * dropped there. Without a running network they all drop.
     */
    public void storeOrDrop(BlockPos pos, List<net.minecraft.world.item.ItemStack> stacks, String what) {
        requireMainThread(level);
        Map<dev.rackmount.storage.ItemKey, Long> items = new java.util.LinkedHashMap<>();
        for (net.minecraft.world.item.ItemStack s : stacks) {
            if (!s.isEmpty()) {
                items.merge(dev.rackmount.storage.ItemKey.of(s), (long) s.getCount(), Long::sum);
            }
        }
        if (items.isEmpty()) {
            return;
        }
        BlockPos at = pos.immutable();
        Running r = runningAt(at);
        RuntimeService service = RuntimeService.current(level.getServer());
        Transit t = new Transit(items, Map.of(), Map.of());
        if (r == null || service == null) {
            drop(at, items);
            return;
        }
        service.transfer(r.host, t::storeInto, left -> {
            if (!left.items().isEmpty()) {
                LOGGER.debug("{} at {}: storage took only part, dropping {}", what, at, left.items());
            }
            drop(at, left.items());
        }, () -> drop(at, items));
    }

    private void drop(BlockPos pos, Map<dev.rackmount.storage.ItemKey, Long> items) {
        items.forEach((key, count) -> {
            long left = count;
            int max = key.toStack(1).getMaxStackSize();
            while (left > 0) {
                int n = (int) Math.min(left, max);
                Block.popResource(level, pos, key.toStack(n));
                left -= n;
            }
        });
    }

    private void storeOrLose(BlockPos pos, Transit t, String what) {
        if (t.isEmpty()) {
            return;
        }
        Running r = runningAt(pos);
        RuntimeService service = RuntimeService.current(level.getServer());
        if (r == null || service == null) {
            LOGGER.warn("{} at {} broken outside a running network: lost {} {}", what, pos, t.fluids(), t.chemicals());
            return;
        }
        service.transfer(r.host, t::storeInto, left -> {
            if (!left.isEmpty()) {
                LOGGER.warn("{} at {} broken: storage is full, lost {} {}", what, pos, left.fluids(), left.chemicals());
            }
        }, () -> LOGGER.warn("{} at {} broken: network stopped, lost {} {}", what, pos, t.fluids(), t.chemicals()));
    }

    /** Interface imports and exports in transit on the network at {@code controller} (tests). */
    public Optional<Integer> interfaceTransfers(BlockPos controller) {
        requireMainThread(level);
        Running r = running.get(controller);
        return r == null ? Optional.empty() : Optional.of(r.interfaces.busy());
    }

    /** The key (Controller) of the network at {@code pos}, if it has exactly one Controller. */
    public Optional<NetworkKey> keyAt(BlockPos pos) {
        requireMainThread(level);
        NetworkIndex.Network<BlockPos> n = index.networkAt(pos);
        if (n == null || n.topology().controllers().size() != 1) {
            return Optional.empty();
        }
        return Optional.of(new NetworkKey(level.dimension(), n.topology().controllers().get(0)));
    }

    /** Machine Racks known to the network at {@code controller} (tests, diagnostics). */
    public Optional<Integer> machineCount(BlockPos controller) {
        requireMainThread(level);
        Running r = running.get(controller);
        return r == null ? Optional.empty() : Optional.of(r.machines.machineCount());
    }

    /** A rack's settings or a UPS Rack's modules changed: recompute its network's power next tick. */
    public void markPowerDirty(BlockPos pos) {
        requireMainThread(level);
        Running r = runningAt(pos);
        if (r != null) {
            r.powerDirty = true;
        }
    }

    /** A player removed {@code capacity} of battery storage at {@code pos}; energy that no longer fits is lost. */
    public void capacityRemoved(BlockPos pos, long capacity) {
        requireMainThread(level);
        Running r = runningAt(pos);
        RuntimeService service = RuntimeService.current(level.getServer());
        if (r != null && service != null && capacity > 0) {
            service.removeCapacity(r.host, capacity);
            r.powerDirty = true;
        }
    }

    /** A Storage Rack's servers or storage priority changed: remount its network's storage next tick. */
    /**
     * Test hook (GameTests): stops the network at {@code controller} as a server stop does, then
     * lets the next rebuild start it again from saved state.
     */
    public void restartNetwork(BlockPos controller) {
        requireMainThread(level);
        Running r = running.remove(controller);
        RuntimeService service = RuntimeService.current(level.getServer());
        if (r != null && service != null) {
            r.terminals.closeAll();
            r.crafting.stopped(level);
            service.stopNetwork(r.host);
        }
        markDirty(controller);
    }

    /** A Pattern Rack's patterns or a Compute Rack's modules changed (DESIGN.md §9). */
    public void markCraftingDirty(BlockPos pos) {
        requireMainThread(level);
        Running r = runningAt(pos);
        if (r != null) {
            r.crafting.dirty = true;
        }
    }

    public void markStorageDirty(BlockPos pos) {
        requireMainThread(level);
        Running r = runningAt(pos);
        if (r != null) {
            r.storage.dirty = true;
        }
    }

    /**
     * A player opens the Terminal at {@code pos}. Empty if it is not part of a running network.
     * The caller opens the menu and attaches it to the session.
     */
    public Optional<TerminalSession> openTerminal(ServerPlayer player, BlockPos pos) {
        requireMainThread(level);
        Running r = runningAt(pos);
        return r == null ? Optional.empty() : Optional.of(r.terminals.open(player, pos));
    }

    /** Mounted storage units and open terminals of the network at {@code controller} (tests, diagnostics). */
    public Optional<int[]> storageStats(BlockPos controller) {
        requireMainThread(level);
        Running r = running.get(controller);
        return r == null ? Optional.empty() : Optional.of(new int[] {r.storage.mountedCount(), r.terminals.sessionCount()});
    }

    /** A Controller block was removed: its network's stored energy is lost. */
    public void controllerRemoved(BlockPos pos) {
        requireMainThread(level);
        RuntimeService service = RuntimeService.current(level.getServer());
        if (service != null && !running.containsKey(pos)) {
            service.registry().removeNetwork(new NetworkKey(level.dimension(), pos.immutable()));
        }
        MachineGroups.get(level.getServer()).removeNetwork(new NetworkKey(level.dimension(), pos.immutable()));
        CraftingJobs.get(level.getServer()).removeNetwork(new NetworkKey(level.dimension(), pos.immutable()), level);
        SecurityMemory.get(level).forget(pos);
        // A running network drops its record when it stops and finds the Controller gone.
    }

    /**
     * Energy offered to the Controller at {@code controller} (main thread, from its capability).
     * Accepts at most the space the network will have once everything already accepted arrives, so
     * nothing is accepted that the pool cannot hold.
     */
    int acceptEnergy(BlockPos controller, int max, boolean simulate) {
        Running r = running.get(controller);
        if (r == null || max <= 0) {
            return 0;
        }
        PowerSnapshot<BlockPos> s = r.link.snapshot();
        long inFlight = r.sentEnergy - s.received();
        long free = s.capacity() - s.stored() - inFlight;
        int accepted = (int) Math.max(0, Math.min(max, free));
        if (!simulate && accepted > 0) {
            r.sentEnergy += accepted;
            r.link.send(accepted);
        }
        return accepted;
    }

    /**
     * Main thread: energy offered to the Energy Input Adapter at {@code adapter}. Taken like the
     * Controller's ({@link #acceptEnergy}) while the adapter is part of a running network and has its
     * ports; whether the network has power does not matter, so an adapter can restart a dead network.
     */
    int acceptEnergyAt(BlockPos adapter, int max, boolean simulate) {
        requireMainThread(level);
        Running r = runningAt(adapter);
        if (r == null || !r.topology.contains(adapter) || (r.ports != null && r.ports.disabled().contains(adapter))) {
            return 0;
        }
        return acceptEnergy(r.controller, max, simulate);
    }

    /** Power of the network the block at {@code pos} is part of, if it is running. */
    public Optional<PowerSnapshot<BlockPos>> powerAt(BlockPos pos) {
        requireMainThread(level);
        Running r = runningAt(pos);
        return r == null ? Optional.empty() : Optional.of(r.link.snapshot());
    }

    /** Power of the network whose Controller is at {@code controller}, if it is running. */
    public Optional<PowerSnapshot<BlockPos>> power(BlockPos controller) {
        requireMainThread(level);
        Running r = running.get(controller);
        return r == null ? Optional.empty() : Optional.of(r.link.snapshot());
    }

    /** What a Machine Rack shows: status and progress in thousandths. */
    /** {@code progress} and each of {@code lanes} 0..1000 (a factory has a lane each, §7.8). */
    public record MachineShown(MachineStatus status, int progress, List<Integer> lanes) {
        public MachineShown {
            lanes = List.copyOf(lanes);
        }

        public MachineShown(MachineStatus status, int progress) {
            this(status, progress, List.of(progress));
        }
    }

    /** What the Machine Rack at {@code pos} shows now, if a running network runs it (main thread). */
    public Optional<MachineShown> machineShown(BlockPos pos) {
        requireMainThread(level);
        Running r = runningAt(pos);
        return r == null ? Optional.empty() : Optional.ofNullable(r.machines.shown(pos));
    }

    private Running runningAt(BlockPos pos) {
        NetworkIndex.Network<BlockPos> n = index.networkAt(pos);
        if (n == null || n.topology().status() != Topology.Status.ONLINE) {
            return null;
        }
        return running.get(n.topology().controllers().get(0));
    }

    // ---- what blocks show (visual only, no neighbour updates) ------------------------------------

    /** Networks that do not run: Controllers show why, racks show offline. */
    private void showInert(Topology<BlockPos> t) {
        ControllerStatus status = ControllerStatus.of(t.status());
        for (BlockPos pos : t.controllers()) {
            setControllerStatus(pos, status);
        }
        for (BlockPos pos : t.positions(NodeKind.RACK)) {
            setRackStatus(pos, RackStatus.OFFLINE);
        }
        StorageMounts.showOffline(level, t);
        MachineWork.showOffline(level, t.positions(NodeKind.RACK));
    }

    /** Running networks: Controller and racks follow the published power state. */
    private void showPower(Running r) {
        PowerSnapshot<BlockPos> s = r.link.snapshot();
        if (!r.statusDirty && s.version() == r.shownVersion) {
            return;
        }
        r.shownVersion = s.version();
        r.statusDirty = false;
        setControllerStatus(r.controller, s.online() ? ControllerStatus.ONLINE : ControllerStatus.NO_POWER);
        for (BlockPos pos : r.topology.positions(NodeKind.RACK)) {
            RackStatus status;
            if (r.ports != null && r.ports.disabled().contains(pos)) {
                status = RackStatus.NO_PORT;
            } else {
                status = s.isPowered(pos) ? RackStatus.ONLINE : RackStatus.NO_POWER;
            }
            setRackStatus(pos, status);
        }
    }

    private void setControllerStatus(BlockPos pos, ControllerStatus status) {
        BlockState state = LoadedBlocks.blockState(level, pos); // never loads a chunk to show a status (§4)
        if (state.getBlock() instanceof ControllerBlock && state.getValue(ControllerBlock.STATUS) != status) {
            level.setBlock(pos, state.setValue(ControllerBlock.STATUS, status), Block.UPDATE_CLIENTS);
        }
    }

    private void setRackStatus(BlockPos pos, RackStatus status) {
        if (LoadedBlocks.blockEntity(level, pos) instanceof dev.rackmount.content.blockentity.CableBlockEntity cable) {
            cable.setStatus(status); // cables keep their adapters' status out of the block state
            return;
        }
        BlockState state = LoadedBlocks.blockState(level, pos); // never loads a chunk to show a status (§4)
        if (state.hasProperty(RackStatus.PROPERTY) && state.getValue(RackStatus.PROPERTY) != status) {
            level.setBlock(pos, state.setValue(RackStatus.PROPERTY, status), Block.UPDATE_CLIENTS);
        }
    }

    // ---- queries -------------------------------------------------------------------------------

    public Optional<NetworkIndex.Network<BlockPos>> networkAt(BlockPos pos) {
        requireMainThread(level);
        return Optional.ofNullable(index.networkAt(pos));
    }

    public PortBudget.Allocation<BlockPos> ports(NetworkIndex.Network<BlockPos> network) {
        Topology<BlockPos> t = network.topology();
        if (t.status() == Topology.Status.ONLINE) {
            Running r = running.get(t.controllers().get(0));
            if (r != null && r.ports != null && r.topology == t) {
                return r.ports;
            }
        }
        return powerSetup(t).ports();
    }

    /** The running network whose controller is at {@code controller}, if it is online. */
    public Optional<NetworkHost<RackNetwork>> host(BlockPos controller) {
        requireMainThread(level);
        Running r = running.get(controller);
        return r == null ? Optional.empty() : Optional.of(r.host);
    }

    Collection<Running> running() {
        return List.copyOf(running.values());
    }

    public ServerLevel level() {
        return level;
    }

    /** Every network of this level, running or not (admin commands). */
    Collection<NetworkIndex.Network<BlockPos>> networks() {
        return List.copyOf(index.networks());
    }

    /** The running network at {@code controller}, if any. */
    Running runningAt(BlockPos controller, boolean exact) {
        return exact ? running.get(controller) : runningAt(controller);
    }
    public boolean hasPendingRebuild() {
        return scheduler != null && scheduler.hasPending();
    }

    public long floodFills() {
        return floodFills;
    }

    /** Recent flood fills, oldest first. */
    public List<RebuildRecord> recentRebuilds() {
        return List.copyOf(log);
    }

    private RebuildScheduler<BlockPos> scheduler() {
        if (scheduler == null) {
            scheduler = new RebuildScheduler<>(RackmountConfig.debounceTicks(), RackmountConfig.maxDelayTicks());
        }
        return scheduler;
    }

    private static void requireMainThread(ServerLevel level) {
        if (!level.getServer().isSameThread()) {
            throw new IllegalStateException("Rackmount networks may only be touched on the server thread");
        }
    }
}
