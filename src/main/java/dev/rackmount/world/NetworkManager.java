package dev.rackmount.world;

import dev.rackmount.config.RackmountConfig;
import dev.rackmount.content.block.ControllerBlock;
import dev.rackmount.content.block.ControllerStatus;
import dev.rackmount.content.block.NetworkBlock;
import dev.rackmount.content.block.RackStatus;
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

import com.mojang.logging.LogUtils;
import dev.rackmount.storage.FluidKey;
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
        /** Its Interface Racks: import buffers and exports (DESIGN.md §14.3). */
        final InterfaceWork interfaces = new InterfaceWork(this);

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

    static Collection<NetworkManager> all() {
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
            if (r.powerDirty) {
                configure(service, r);
            }
            service.tick(r.host, now);
            r.storage.tick(level, service);
            r.terminals.tick(service, now);
            r.machines.tick(level, service, now);
            r.interfaces.tick(level, service, now);
            showPower(r);
        }
    }

    private void rebuild(RuntimeService service) {
        Set<BlockPos> due = scheduler.poll(level.getGameTime());
        if (due.isEmpty()) {
            return;
        }
        NetworkIndex.Result<BlockPos> result = index.rebuild(due, view, RackmountConfig.MAX_NETWORK_BLOCKS.get());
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
            BlockEntity be = level.getBlockEntity(pos);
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
                RackmountConfig.RESTART_DELAY_TICKS.get()), ports);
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

    /** A Machine Rack's slots or settings changed: look at its recipe again next tick. */
    public void markMachineDirty(BlockPos pos) {
        requireMainThread(level);
        Running r = runningAt(pos);
        if (r != null) {
            r.machines.markDirty(pos);
        }
    }

    /** A Machine Rack was broken: it leaves its group and its network forgets it now. */
    public void machineRemoved(BlockPos pos) {
        requireMainThread(level);
        NetworkIndex.Network<BlockPos> n = index.networkAt(pos);
        if (n != null && !n.topology().controllers().isEmpty()) {
            NetworkKey key = new NetworkKey(level.dimension(), n.topology().controllers().get(0));
            MachineGroups.get(level.getServer()).removeMember(key, pos.immutable());
        }
        Running r = runningAt(pos);
        RuntimeService service = RuntimeService.current(level.getServer());
        if (r != null && service != null) {
            r.machines.removed(pos.immutable(), service);
        }
    }

    /** An Interface Rack's export settings changed. */
    public void interfaceChanged(BlockPos pos) {
        requireMainThread(level);
        Running r = runningAt(pos);
        if (r != null) {
            r.interfaces.changed(pos.immutable());
        }
    }

    /**
     * An Interface Rack was broken (its items already dropped): its buffered fluid goes back to the
     * network if it runs; fluid cannot be dropped, so otherwise it is logged as lost.
     */
    public void interfaceRemoved(BlockPos pos, Map<FluidKey, Long> fluids) {
        requireMainThread(level);
        if (fluids.isEmpty()) {
            return;
        }
        Running r = runningAt(pos);
        RuntimeService service = RuntimeService.current(level.getServer());
        if (r == null || service == null) {
            fluids.forEach((k, v) -> LOGGER.warn("Interface Rack at {} broken outside a running network: {} mB of {} lost",
                    pos, v, k));
            return;
        }
        BlockPos at = pos.immutable();
        Map<FluidKey, Long> copy = Map.copyOf(fluids);
        service.transfer(r.host, n -> {
            Map<FluidKey, Long> left = new HashMap<>();
            copy.forEach((k, v) -> left.put(k, v - n.accessibleFluids().map(st -> StorageOps.insertUpTo(st, k, v)).orElse(0L)));
            return left;
        }, left -> InterfaceWork.toBuffer(level, at, Map.of(), left), () -> InterfaceWork.toBuffer(level, at, Map.of(), copy));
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

    /** Power of the network whose Controller is at {@code controller}, if it is running. */
    public Optional<PowerSnapshot<BlockPos>> power(BlockPos controller) {
        requireMainThread(level);
        Running r = running.get(controller);
        return r == null ? Optional.empty() : Optional.of(r.link.snapshot());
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
        BlockState state = level.getBlockState(pos);
        if (state.getBlock() instanceof ControllerBlock && state.getValue(ControllerBlock.STATUS) != status) {
            level.setBlock(pos, state.setValue(ControllerBlock.STATUS, status), Block.UPDATE_CLIENTS);
        }
    }

    private void setRackStatus(BlockPos pos, RackStatus status) {
        BlockState state = level.getBlockState(pos);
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
