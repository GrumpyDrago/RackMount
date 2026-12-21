package dev.rackmount.world;

import com.mojang.logging.LogUtils;
import dev.rackmount.config.RackmountConfig;
import dev.rackmount.content.block.RackStatus;
import dev.rackmount.core.power.PowerSnapshot;
import dev.rackmount.core.security.Permission;
import dev.rackmount.core.storage.NetworkStorage;
import dev.rackmount.core.storage.Reservation;
import dev.rackmount.core.storage.StorageTransaction;
import dev.rackmount.core.storage.StorageView;
import dev.rackmount.packet.CraftingPayloads;
import dev.rackmount.packet.TerminalContentsPayload;
import dev.rackmount.storage.ChemicalBridge;
import dev.rackmount.storage.ChemicalKey;
import dev.rackmount.storage.FluidKey;
import dev.rackmount.storage.ItemKey;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.capability.IFluidHandler;
import net.neoforged.neoforge.fluids.capability.IFluidHandlerItem;
import net.neoforged.neoforge.network.PacketDistributor;
import org.slf4j.Logger;

/**
 * The open Terminals of one running network (DESIGN.md §14.4). Main thread only.
 *
 * <p>Contents: while any terminal is open, the network tracks changes; every
 * {@code terminalSyncTicks} the hub collects them into its own copy and sends them to each player.
 * A player who just opened a terminal gets the full list from that copy.
 *
 * <p>Moving items: every move is a storage transaction on the network thread (CLAUDE.md rule 5).
 * Items leave the player before the request and whatever storage does not take comes back; items
 * leave storage before they are handed out, and what the player cannot hold is dropped at their
 * feet. If the network stops before a request runs, the items go back to the player. Nothing is
 * ever both in storage and with the player.
 */
final class TerminalHub {

    private static final Logger LOGGER = LogUtils.getLogger();
    /** Entries per contents packet. */
    private static final int CHUNK = 512;

    /** What the network sent: everything (after start of tracking) or what changed. */
    private record Contents(boolean full, Map<ItemKey, Long> items, Map<FluidKey, Long> fluids,
                            Map<ChemicalKey, Long> chemicals) {
    }

    private final NetworkManager.Running running;
    private final List<TerminalSession> sessions = new ArrayList<>();
    private final StorageView<ItemKey> items = new StorageView<>();
    private final StorageView<FluidKey> fluids = new StorageView<>();
    private final StorageView<ChemicalKey> chemicals = new StorageView<>();
    /** The network tracks changes for us. */
    private boolean tracking;
    /** {@link #items}, {@link #fluids} and {@link #chemicals} hold a full copy. */
    private boolean ready;
    private boolean queryInFlight;
    /** Game time of the last delta query (or of the start of tracking). */
    private long lastSync;

    TerminalHub(NetworkManager.Running running) {
        this.running = running;
    }

    TerminalSession open(ServerPlayer player, BlockPos terminal) {
        TerminalSession session = new TerminalSession(player, terminal, this);
        sessions.add(session);
        return session;
    }

    int sessionCount() {
        return sessions.size();
    }

    /** The network stops: close every terminal screen on it. */
    void closeAll() {
        for (TerminalSession s : List.copyOf(sessions)) {
            s.closed = true;
            if (s.player.containerMenu == s.menu) {
                s.player.closeContainer();
            }
        }
        sessions.clear();
    }

    // ---- per tick ------------------------------------------------------------------------------

    void tick(NetworkManager manager, RuntimeService service, long now) {
        PowerSnapshot<BlockPos> power = running.link.snapshot();
        sessions.removeIf(s -> {
            if (s.wireless && !s.closed && !inRange(s)) {
                // Follow the player to another Access Point of the network, or end.
                manager.accessPointNear(running, s.player).ifPresentOrElse(a -> s.terminal = a, () -> s.closed = true);
                if (s.closed && s.player.containerMenu == s.menu) {
                    s.player.closeContainer();
                    s.player.displayClientMessage(net.minecraft.network.chat.Component.translatable(
                            "message.rackmount.wireless.out_of_range"), true);
                }
            }
            boolean gone = s.closed || s.menu == null || s.player.isRemoved() || s.player.containerMenu != s.menu
                    || !running.topology.contains(s.terminal);
            if (gone && !s.closed) {
                s.closed = true;
                if (s.player.containerMenu == s.menu) {
                    s.player.closeContainer(); // the terminal left this network
                }
            }
            return gone;
        });
        for (TerminalSession s : sessions) {
            if (running.ports != null && running.ports.disabled().contains(s.terminal)) {
                s.status = RackStatus.NO_PORT;
            } else {
                s.status = power.isPowered(s.terminal) ? RackStatus.ONLINE : RackStatus.NO_POWER;
            }
        }
        if (sessions.isEmpty()) {
            if (tracking && !queryInFlight) {
                service.post(running.host, n -> {
                    n.items().stopTracking();
                    n.fluids().stopTracking();
                    n.chemicals().stopTracking();
                });
                tracking = false;
                ready = false;
                items.clear();
                fluids.clear();
                chemicals.clear();
            }
            return;
        }
        if (ready) {
            for (TerminalSession s : sessions) {
                if (!s.initialized) {
                    sendFull(s);
                    sendJobs(s, lastJobs);
                }
            }
        }
        for (TerminalSession s : sessions) {
            if (s.menu != null && s.craftablesSent != running.crafting.craftablesVersion()) {
                s.craftablesSent = running.crafting.craftablesVersion();
                sendCrafting(s, new CraftingPayloads.Craftables(s.menu.containerId,
                        List.copyOf(running.crafting.craftables())));
            }
        }
        if (queryInFlight) {
            return;
        }
        if (!tracking) {
            tracking = true;
            lastSync = now;
            queryInFlight = true;
            service.transfer(running.host,
                    n -> new Contents(true, n.items().startTracking(), n.fluids().startTracking(),
                            n.chemicals().startTracking()),
                    this::received, this::queryFailed);
        } else if (now - lastSync >= RackmountConfig.TERMINAL_SYNC_TICKS.get()) {
            lastSync = now;
            queryInFlight = true;
            service.transfer(running.host,
                    n -> new Contents(false, n.items().drainChanges(), n.fluids().drainChanges(),
                            n.chemicals().drainChanges()),
                    this::received, this::queryFailed);
        }
    }

    private void received(Contents c) {
        queryInFlight = false;
        if (c.full()) {
            items.reset(c.items());
            fluids.reset(c.fluids());
            chemicals.reset(c.chemicals());
            ready = true;
            for (TerminalSession s : sessions) {
                sendFull(s);
            }
            return;
        }
        items.apply(c.items());
        fluids.apply(c.fluids());
        chemicals.apply(c.chemicals());
        if (c.items().isEmpty() && c.fluids().isEmpty() && c.chemicals().isEmpty()) {
            return;
        }
        for (TerminalSession s : sessions) {
            if (s.initialized) {
                send(s, false, c.items(), c.fluids(), c.chemicals());
            }
        }
    }

    private void queryFailed() {
        queryInFlight = false;
        tracking = false;
        ready = false;
    }

    private void sendFull(TerminalSession s) {
        send(s, true, items.asMap(), fluids.asMap(), chemicals.asMap());
        s.initialized = true;
    }

    /** Sends in parts of at most {@value #CHUNK} entries; only the first part resets. */
    private static void send(TerminalSession s, boolean reset, Map<ItemKey, Long> itemMap, Map<FluidKey, Long> fluidMap,
                             Map<ChemicalKey, Long> chemicalMap) {
        if (s.menu == null) {
            return;
        }
        List<Map.Entry<ItemKey, Long>> itemList = new ArrayList<>(itemMap.entrySet());
        List<Map.Entry<FluidKey, Long>> fluidList = new ArrayList<>(fluidMap.entrySet());
        List<Map.Entry<ChemicalKey, Long>> chemicalList = new ArrayList<>(chemicalMap.entrySet());
        int i = 0;
        int f = 0;
        int c = 0;
        boolean first = true;
        while (first || i < itemList.size() || f < fluidList.size() || c < chemicalList.size()) {
            int itemEnd = Math.min(itemList.size(), i + CHUNK);
            int room = CHUNK - (itemEnd - i);
            int fluidEnd = Math.min(fluidList.size(), f + Math.max(0, room));
            room -= fluidEnd - f;
            int chemicalEnd = Math.min(chemicalList.size(), c + Math.max(0, room));
            TerminalContentsPayload payload = new TerminalContentsPayload(s.menu.containerId, reset && first,
                    List.copyOf(itemList.subList(i, itemEnd)), List.copyOf(fluidList.subList(f, fluidEnd)),
                    List.copyOf(chemicalList.subList(c, chemicalEnd)));
            PacketDistributor.sendToPlayer(s.player, payload);
            s.sent(payload);
            i = itemEnd;
            f = fluidEnd;
            c = chemicalEnd;
            first = false;
        }
    }

    // ---- crafting (DESIGN.md §9.3) --------------------------------------------------------------

    private List<CraftingWork.JobView> lastJobs = List.of();

    /** Crafting packets go only to connections that have the channel (a mod client always has). */
    private static void sendCrafting(TerminalSession s, net.minecraft.network.protocol.common.custom.CustomPacketPayload payload) {
        if (s.player.connection.hasChannel(payload)) {
            PacketDistributor.sendToPlayer(s.player, payload);
        }
    }

    void sendJobs(List<CraftingWork.JobView> jobs) {
        lastJobs = List.copyOf(jobs);
        for (TerminalSession s : sessions) {
            if (s.initialized) {
                sendJobs(s, lastJobs);
            }
        }
    }

    private static void sendJobs(TerminalSession s, List<CraftingWork.JobView> jobs) {
        if (s.menu == null) {
            return;
        }
        List<CraftingPayloads.Job> list = new ArrayList<>();
        for (CraftingWork.JobView j : jobs) {
            list.add(new CraftingPayloads.Job(j.id(), j.target(), j.amount(), j.done(), j.total(), j.status().ordinal(),
                    j.requester() == null ? "" : j.requester()));
        }
        sendCrafting(s, new CraftingPayloads.Jobs(s.menu.containerId, list));
    }

    void sendPreview(TerminalSession s, int id, dev.rackmount.core.crafting.CraftPlan<ItemKey, dev.rackmount.crafting.EncodedPattern> plan,
                     boolean compute) {
        if (s.menu == null || s.closed) {
            return;
        }
        List<CraftingPayloads.Row> rows = new ArrayList<>();
        for (ItemKey k : plan.keys()) {
            rows.add(new CraftingPayloads.Row(k, plan.fromStorage().getOrDefault(k, 0L), plan.produced().getOrDefault(k, 0L),
                    plan.missing().getOrDefault(k, 0L)));
        }
        sendCrafting(s, new CraftingPayloads.Preview(s.menu.containerId, id, plan.target(),
                plan.amount(), plan.status().ordinal(), compute, plan.jobSize(), rows, List.copyOf(plan.missingTargets())));
    }

    void requestCraft(TerminalSession s, ItemKey key, int amount) {
        if (usable(s)) {
            running.crafting.request(s, key, amount);
        }
    }

    void startCraft(TerminalSession s, int id) {
        if (usable(s)) {
            running.crafting.start(s, id);
        }
    }

    void cancelJob(TerminalSession s, long id) {
        if (usable(s)) {
            running.crafting.cancel(s, id);
        }
    }

    private boolean inRange(TerminalSession s) {
        if (!running.topology.contains(s.terminal) || s.player.level() != s.player.serverLevel()
                || !(LoadedBlocks.blockEntity(s.player.serverLevel(), s.terminal) instanceof dev.rackmount.content.blockentity.AccessPointRackBlockEntity)) {
            return false;
        }
        double range = RackmountConfig.ACCESS_POINT_RANGE.get();
        return s.player.distanceToSqr(s.terminal.getX() + 0.5, s.terminal.getY() + 0.5, s.terminal.getZ() + 0.5) <= range * range;
    }

    // ---- moving items --------------------------------------------------------------------------

    private boolean usable(TerminalSession s) {
        return !s.closed && s.menu != null && s.status == RackStatus.ONLINE && s.player.containerMenu == s.menu;
    }

    /** Usable, and the player has {@code permission} on this network (DESIGN.md §10). */
    private boolean usable(TerminalSession s, Permission permission) {
        return usable(s) && !NetworkManager.get(s.player.serverLevel()).denied(s.player, s.terminal, permission);
    }

    void insertCarried(TerminalSession s, boolean one) {
        if (!usable(s) || s.menu.getCarried().isEmpty() || !usable(s, Permission.INSERT)) {
            return;
        }
        ItemStack carried = s.menu.getCarried();
        ItemStack moving = one ? carried.split(1) : carried.copyAndClear();
        s.menu.setCarried(carried);
        insert(s, moving, true);
    }

    void insertFromSlot(TerminalSession s, Slot slot) {
        if (!usable(s) || !slot.hasItem() || !usable(s, Permission.INSERT)) {
            return;
        }
        ItemStack moving = slot.remove(slot.getItem().getCount());
        slot.setChanged();
        insert(s, moving, false);
    }

    /** {@code moving} has already left the player. */
    private void insert(TerminalSession s, ItemStack moving, boolean toCursor) {
        if (moving.isEmpty()) {
            return;
        }
        ItemKey key = ItemKey.of(moving);
        int count = moving.getCount();
        RuntimeService.get(s.player.server).transfer(running.host,
                n -> n.accessibleItems().map(st -> insertUpTo(st, key, count)).orElse(0L),
                moved -> Transfers.give(s.player, s.menu, key.toStack((int) (count - moved)), toCursor),
                () -> Transfers.give(s.player, s.menu, moving, toCursor));
    }

    void extract(TerminalSession s, ItemKey key, int amount, boolean toInventory) {
        if (!usable(s, Permission.EXTRACT)) {
            return;
        }
        int max = key.toStack(1).getMaxStackSize();
        int wanted = Math.clamp(amount, 1, max);
        RuntimeService.get(s.player.server).transfer(running.host,
                n -> n.accessibleItems().map(st -> extractUpTo(st, key, wanted)).orElse(0L),
                got -> Transfers.give(s.player, s.menu, key.toStack(got.intValue()), !toInventory),
                () -> { });
    }

    /**
     * Fills the container on the cursor. The container leaves the cursor, exactly the amount it
     * accepts is taken from storage (all or nothing), and it comes back filled.
     */
    void fill(TerminalSession s, FluidKey key) {
        if (!usable(s) || s.menu.getCarried().isEmpty() || !usable(s, Permission.EXTRACT)) {
            return;
        }
        ItemStack container = s.menu.getCarried().copyWithCount(1);
        IFluidHandlerItem probe = container.getCapability(Capabilities.FluidHandler.ITEM);
        if (probe == null) {
            return;
        }
        int wanted = probe.fill(key.toStack(Integer.MAX_VALUE), IFluidHandler.FluidAction.SIMULATE);
        if (wanted <= 0) {
            return;
        }
        s.menu.getCarried().shrink(1);
        RuntimeService service = RuntimeService.get(s.player.server);
        service.transfer(running.host,
                n -> n.accessibleFluids().map(st -> extractExact(st, key, wanted)).orElse(0L),
                got -> {
                    if (got == 0) {
                        Transfers.give(s.player, s.menu, container, true);
                        return;
                    }
                    IFluidHandlerItem handler = container.getCapability(Capabilities.FluidHandler.ITEM);
                    int filled = handler == null ? 0 : handler.fill(key.toStack(got.intValue()), IFluidHandler.FluidAction.EXECUTE);
                    ItemStack result = handler == null ? container : handler.getContainer();
                    if (filled < got) {
                        returnFluid(service, key, got - filled);
                    }
                    Transfers.give(s.player, s.menu, result, true);
                },
                () -> Transfers.give(s.player, s.menu, container, true));
    }

    /**
     * Pours the container on the cursor in. Storage takes all of its fluid or none; only then is the
     * container emptied.
     */
    void pour(TerminalSession s) {
        if (!usable(s) || s.menu.getCarried().isEmpty() || !usable(s, Permission.INSERT)) {
            return;
        }
        ItemStack container = s.menu.getCarried().copyWithCount(1);
        IFluidHandlerItem probe = container.getCapability(Capabilities.FluidHandler.ITEM);
        FluidStack offered = probe == null ? FluidStack.EMPTY : probe.drain(Integer.MAX_VALUE, IFluidHandler.FluidAction.SIMULATE);
        if (offered.isEmpty()) {
            pourChemical(s);
            return;
        }
        FluidKey key = FluidKey.of(offered);
        int amount = offered.getAmount();
        s.menu.getCarried().shrink(1);
        RuntimeService service = RuntimeService.get(s.player.server);
        service.transfer(running.host,
                n -> n.accessibleFluids().map(st -> insertExact(st, key, amount)).orElse(0L),
                stored -> {
                    if (stored == 0) {
                        Transfers.give(s.player, s.menu, container, true);
                        return;
                    }
                    IFluidHandlerItem handler = container.getCapability(Capabilities.FluidHandler.ITEM);
                    FluidStack drained = handler == null ? FluidStack.EMPTY
                            : handler.drain(key.toStack(amount), IFluidHandler.FluidAction.EXECUTE);
                    if (drained.getAmount() < amount) {
                        // The container broke its own simulation: take back what it did not give.
                        takeBackFluid(service, key, amount - drained.getAmount());
                    }
                    Transfers.give(s.player, s.menu, handler == null ? container : handler.getContainer(), true);
                },
                () -> Transfers.give(s.player, s.menu, container, true));
    }

    // ---- chemicals (Mekanism chemical tank items, DESIGN.md §12) --------------------------------------

    /**
     * Like {@link #fill}, for a chemical: up to what the tank item accepts at once (a tank, unlike a
     * bucket, can be partly full). What it then refuses goes back to storage.
     */
    void fillChemical(TerminalSession s, ChemicalKey key) {
        if (!usable(s) || s.menu.getCarried().isEmpty() || !usable(s, Permission.EXTRACT)) {
            return;
        }
        ItemStack container = s.menu.getCarried().copyWithCount(1);
        long wanted = ChemicalBridge.get().item(container).map(h -> h.insert(key, Long.MAX_VALUE / 4, true)).orElse(0L);
        if (wanted <= 0) {
            return;
        }
        s.menu.getCarried().shrink(1);
        RuntimeService service = RuntimeService.get(s.player.server);
        service.transfer(running.host,
                n -> n.accessibleChemicals().map(st -> extractUpTo(st, key, wanted)).orElse(0L), // tanks fill partly
                got -> {
                    if (got == 0) {
                        Transfers.give(s.player, s.menu, container, true);
                        return;
                    }
                    long filled = ChemicalBridge.get().item(container).map(h -> h.insert(key, got, false)).orElse(0L);
                    if (filled < got) {
                        returnChemical(service, key, got - filled);
                    }
                    Transfers.give(s.player, s.menu, container, true);
                },
                () -> Transfers.give(s.player, s.menu, container, true));
    }

    /** Like {@link #pour}, for the chemical of a tank item: storage takes all of it or none. */
    private void pourChemical(TerminalSession s) {
        ItemStack container = s.menu.getCarried().copyWithCount(1);
        ChemicalBridge.Amount offered = ChemicalBridge.get().contained(container).orElse(null);
        if (offered == null || offered.amount() <= 0) {
            return;
        }
        ChemicalKey key = offered.key();
        long amount = ChemicalBridge.get().item(container).map(h -> h.extract(key, offered.amount(), true)).orElse(0L);
        if (amount <= 0) {
            return;
        }
        s.menu.getCarried().shrink(1);
        RuntimeService service = RuntimeService.get(s.player.server);
        service.transfer(running.host,
                n -> n.accessibleChemicals().map(st -> insertExact(st, key, amount)).orElse(0L),
                stored -> {
                    if (stored == 0) {
                        Transfers.give(s.player, s.menu, container, true);
                        return;
                    }
                    long drained = ChemicalBridge.get().item(container).map(h -> h.extract(key, amount, false)).orElse(0L);
                    if (drained < amount) {
                        takeBackChemical(service, key, amount - drained);
                    }
                    Transfers.give(s.player, s.menu, container, true);
                },
                () -> Transfers.give(s.player, s.menu, container, true));
    }

    private void returnChemical(RuntimeService service, ChemicalKey key, long amount) {
        service.transfer(running.host, n -> n.accessibleChemicals().map(st -> insertUpTo(st, key, amount)).orElse(0L),
                stored -> {
                    if (stored < amount) {
                        LOGGER.warn("A tank refused {} mB of {} it said it would take; {} mB could not be stored",
                                amount, key, amount - stored);
                    }
                }, () -> LOGGER.warn("Lost {} mB of {}: network stopped while returning it", amount, key));
    }

    private void takeBackChemical(RuntimeService service, ChemicalKey key, long amount) {
        service.transfer(running.host, n -> n.accessibleChemicals().map(st -> extractUpTo(st, key, amount)).orElse(0L),
                taken -> {
                    if (taken < amount) {
                        LOGGER.warn("A tank gave {} mB less {} than it said; {} mB could not be taken back",
                                amount, key, amount - taken);
                    }
                }, () -> { });
    }

    private void returnFluid(RuntimeService service, FluidKey key, long amount) {
        service.transfer(running.host, n -> n.accessibleFluids().map(st -> insertUpTo(st, key, amount)).orElse(0L),
                stored -> {
                    if (stored < amount) {
                        LOGGER.warn("A container refused {} mB of {} it said it would take; {} mB could not be stored",
                                amount, key, amount - stored);
                    }
                }, () -> LOGGER.warn("Lost {} mB of {}: network stopped while returning it", amount, key));
    }

    private void takeBackFluid(RuntimeService service, FluidKey key, long amount) {
        service.transfer(running.host, n -> n.accessibleFluids().map(st -> extractUpTo(st, key, amount)).orElse(0L),
                taken -> {
                    if (taken < amount) {
                        LOGGER.warn("A container gave {} mB less {} than it said; {} mB could not be taken back",
                                amount, key, amount - taken);
                    }
                }, () -> { });
    }

    // ---- transactions (network thread) -----------------------------------------------------------

    private static <K> long insertUpTo(NetworkStorage<K> storage, K key, long amount) {
        StorageTransaction<K> tx = storage.begin();
        long moved = tx.reserveInsertUpTo(key, amount).commit();
        tx.commit();
        return moved;
    }

    private static <K> long insertExact(NetworkStorage<K> storage, K key, long amount) {
        StorageTransaction<K> tx = storage.begin();
        Reservation<K> r = tx.reserveInsert(key, amount);
        if (r == null) {
            return 0;
        }
        long moved = r.commit();
        tx.commit();
        return moved;
    }

    private static <K> long extractUpTo(NetworkStorage<K> storage, K key, long amount) {
        StorageTransaction<K> tx = storage.begin();
        long moved = tx.reserveExtractUpTo(key, amount).commit();
        tx.commit();
        return moved;
    }

    private static <K> long extractExact(NetworkStorage<K> storage, K key, long amount) {
        StorageTransaction<K> tx = storage.begin();
        Reservation<K> r = tx.reserveExtract(key, amount);
        if (r == null) {
            return 0;
        }
        long moved = r.commit();
        tx.commit();
        return moved;
    }
}
