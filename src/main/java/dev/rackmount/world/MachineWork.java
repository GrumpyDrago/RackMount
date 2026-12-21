package dev.rackmount.world;

import dev.rackmount.config.RackmountConfig;
import dev.rackmount.content.blockentity.MachineRackBlockEntity;
import dev.rackmount.content.blockentity.MachineStatus;
import dev.rackmount.core.network.NodeKind;
import dev.rackmount.core.processing.MachineGroup;
import dev.rackmount.core.processing.MachineLink;
import dev.rackmount.core.processing.Machines;
import dev.rackmount.core.processing.RoundRobin;
import dev.rackmount.data.ServerType;
import dev.rackmount.data.ServerTypes;
import dev.rackmount.processing.MachineHandler;
import dev.rackmount.processing.MachineHandlers;
import dev.rackmount.storage.ChemicalKey;
import dev.rackmount.storage.FluidKey;
import dev.rackmount.storage.ItemKey;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;

/**
 * The main-thread half of a network's Machine Racks (DESIGN.md §7.4, §7.5). Main thread only
 * (CLAUDE.md rule 1).
 *
 * <p>The network thread keeps time and energy ({@link Machines}); this class
 * <ul>
 * <li>looks up each rack's recipe in its input slots and tells the network how many operations the
 * slots allow ({@code maxOps});</li>
 * <li>applies the operations the network finished: one at a time, on copies of every slot involved,
 * taking the inputs and placing every output; only if the whole operation fits is it written back.
 * Items never leave the racks' slots in between, so an operation is applied fully or not at all and
 * nothing is ever in two places (CLAUDE.md rule 5);</li>
 * <li>shows status and progress in the racks' screens.</li>
 * </ul>
 *
 * <p>Groups: Parallel members share their input and output slots. A Chain member's outputs go to
 * the input slots of the members its edges lead to (round-robin among those that take them); what
 * no edge takes goes to its own output slots. A group that is not valid stops all its members.
 *
 * <p>Chemicals (DESIGN.md §12): a rack whose handler uses chemicals has a tank. The network keeps it
 * topped up with the chemical the current recipe takes (and takes back a different one); an
 * operation takes its chemical from the tank in the same all-or-nothing step as its items.
 *
 * <p>Fluids (DESIGN.md §7.3) work the same way: a rack whose handler uses fluids has a fluid tank the
 * network keeps topped up. A recipe's fluid output goes into the rack's fluid output tank in the
 * same all-or-nothing step (no room: the operation does not run), and from there into the network's
 * fluid storage.
 */
final class MachineWork {

    /** What this class knows about one rack. */
    private static final class Entry {
        long version;
        /** The operation as the rack's upgrades change it (DESIGN.md §7.7); what the network runs. */
        MachineHandler.Operation op;
        /** {@link #op} before upgrades: worked out again with the upgrades as they are when ops finish. */
        MachineHandler.Operation baseOp;
        /** The lend's operation as the rack's upgrades change it. */
        MachineHandler.Operation lentOp;
        /** A factory's lanes (DESIGN.md §7.8): each lane's operation, before and after upgrades; null otherwise. */
        MachineHandler.Operation[] laneOps;
        MachineHandler.Operation[] laneBase;
        MachineStatus reason = MachineStatus.IDLE;
        /** The status the rack's faces last showed (Phase 23): sent to clients only when it changes. */
        MachineStatus shownVisual;
        boolean registered;
        long sentIdle = -1;
        boolean sentAutoSleep;
        /** Lent to a crafting job (DESIGN.md §9.3): runs the job's batch instead of its own slots. */
        CraftingWork.Lend lend;
        /** Work versions of the current lend start here; versions up to lentUntil ran some lend. */
        long lendFrom;
        long lentUntil = -1;
        /** A tank refill or return is in transit: the tank is not touched by anything else. */
        boolean tankBusy;
        /** Chemicals the network had none of, with the game time to ask again. */
        final Map<ChemicalKey, Long> missing = new HashMap<>();
        /** A fluid tank refill or return is in transit. */
        boolean fluidBusy;
        /** The fluid output tank is being emptied into the network. */
        boolean fluidOutBusy;
        /** Game time to try emptying the fluid output tank again (storage was full), or -1. */
        long flushRetry = -1;
        /** Fluids the network had none of, with the game time to ask again. */
        final Map<FluidKey, Long> missingFluids = new HashMap<>();
        /** The rack's block entity, kept until it is removed (saves a world lookup per use; DESIGN.md §16.6). */
        MachineRackBlockEntity be;
    }

    private final NetworkManager.Running running;
    private final MachineLink<BlockPos> link;
    private final Map<BlockPos, Entry> racks = new LinkedHashMap<>();
    private final Set<BlockPos> dirty = new LinkedHashSet<>();
    private final RoundRobin<BlockPos> roundRobin = new RoundRobin<>();
    /** Group of each member; refreshed when groups, types or the topology change. */
    private Map<BlockPos, MachineGroup<BlockPos, ItemKey>> memberOf = Map.of();
    private Set<Integer> badGroups = Set.of();
    /** The rack set must be re-read from the topology. */
    boolean topologyChanged = true;
    private int typesVersion = -1;
    private int groupsVersion = -1;
    private long lastStatus;
    /**
     * Changes whenever a rack may have become idle (every {@link #resolve}, a rack leaving): the
     * autocrafting looks for idle racks again only then (DESIGN.md §16.6).
     */
    private long idleVersion;

    MachineWork(NetworkManager.Running running, MachineLink<BlockPos> link) {
        this.running = running;
        this.link = link;
    }

    void markDirty(BlockPos pos) {
        dirty.add(pos.immutable());
        // A Parallel group's members work on each other's slots: they all look again.
        group(pos).filter(g -> g.mode() == MachineGroup.Mode.PARALLEL).ifPresent(g -> dirty.addAll(g.members()));
    }

    /** The rack's block is gone: forget it now (its group membership is removed by the caller). */
    void removed(ServerLevel level, BlockPos pos, RuntimeService service) {
        Entry e = racks.remove(pos);
        if (e != null && e.lend != null) {
            running.crafting.lost(level, e.lend);
        }
        if (e != null && e.registered) {
            service.post(running.host, n -> n.machines().remove(pos));
        }
        roundRobin.forget(pos);
        topologyChanged = true;
    }

    int machineCount() {
        return racks.size();
    }

    // ---- per tick ------------------------------------------------------------------------------

    void tick(ServerLevel level, RuntimeService service, long now) {
        MachineGroups groups = MachineGroups.get(level.getServer());
        if (topologyChanged) {
            syncRacks(level, service);
        }
        if (topologyChanged || typesVersion != ServerTypes.version() || groupsVersion != groups.version()) {
            typesVersion = ServerTypes.version();
            groupsVersion = groups.version();
            refreshGroups(level, groups);
            dirty.addAll(racks.keySet());
            topologyChanged = false;
        }
        link.drain(c -> apply(level, c));
        if (!dirty.isEmpty()) {
            List<BlockPos> due = List.copyOf(dirty);
            dirty.clear();
            for (BlockPos pos : due) {
                resolve(level, service, pos);
            }
        }
        if (now - lastStatus >= RackmountConfig.MACHINE_STATUS_TICKS.get()) {
            lastStatus = now;
            racks.forEach((pos, e) -> {
                boolean again = e.missing.values().removeIf(retry -> retry <= now);
                again |= e.missingFluids.values().removeIf(retry -> retry <= now);
                if (e.flushRetry >= 0 && e.flushRetry <= now) {
                    e.flushRetry = -1;
                    again = true;
                }
                if (again) {
                    dirty.add(pos); // ask the network for the chemical or fluid again
                }
                // The faces follow the status (Phase 23): a block update only when it changes.
                NetworkManager.MachineShown sh = shown(pos);
                MachineStatus status = sh == null ? null : sh.status();
                if (status != e.shownVisual) {
                    e.shownVisual = status;
                    rack(level, pos).ifPresent(MachineRackBlockEntity::refreshVisual);
                }
            });
        }
    }

    /** Registers the network's Machine Racks with its thread and forgets those that are gone. */
    private void syncRacks(ServerLevel level, RuntimeService service) {
        Set<BlockPos> present = new HashSet<>();
        for (BlockPos pos : running.topology.positions(NodeKind.RACK)) {
            if (LoadedBlocks.blockEntity(level, pos) instanceof MachineRackBlockEntity) {
                present.add(pos);
                racks.computeIfAbsent(pos, p -> new Entry());
            }
        }
        var it = racks.entrySet().iterator();
        while (it.hasNext()) {
            var me = it.next();
            if (!present.contains(me.getKey())) {
                BlockPos pos = me.getKey();
                if (me.getValue().lend != null) {
                    running.crafting.lost(level, me.getValue().lend);
                }
                if (me.getValue().registered) {
                    service.post(running.host, n -> n.machines().remove(pos));
                }
                roundRobin.forget(pos);
                it.remove();
                idleVersion++;
            }
        }
    }

    /** Re-reads the network's groups, checks them and shows membership and overhead on the racks. */
    private void refreshGroups(ServerLevel level, MachineGroups groups) {
        Map<BlockPos, MachineGroup<BlockPos, ItemKey>> map = new HashMap<>();
        Set<Integer> bad = new HashSet<>();
        long overhead = RackmountConfig.GROUP_OVERHEAD.get();
        int maxSize = RackmountConfig.MAX_GROUP_SIZE.get();
        Map<BlockPos, long[]> shown = new HashMap<>();
        for (MachineGroup<BlockPos, ItemKey> g : groups.groups(running.key)) {
            List<BlockPos> live = g.members().stream().filter(racks::containsKey).toList();
            if (!g.problems(p -> ServerType.parallelKey(rack(level, p).flatMap(MachineRackBlockEntity::typeId).orElse(null)), maxSize)
                    .isEmpty()) {
                bad.add(g.id());
            }
            for (int i = 0; i < live.size(); i++) {
                map.put(live.get(i), g);
                shown.put(live.get(i), new long[] {g.id(), i == 0 ? 0 : overhead});
            }
        }
        for (BlockPos pos : racks.keySet()) {
            long[] s = shown.getOrDefault(pos, new long[] {-1, 0});
            rack(level, pos).ifPresent(r -> r.setGroup((int) s[0], s[1]));
        }
        memberOf = map;
        badGroups = bad;
    }

    private static Optional<MachineRackBlockEntity> lookup(ServerLevel level, BlockPos pos) {
        // Never load a chunk: a rack in an unloaded chunk is absent (DESIGN.md §4).
        return LoadedBlocks.blockEntity(level, pos) instanceof MachineRackBlockEntity r ? Optional.of(r) : Optional.empty();
    }

    private Optional<MachineRackBlockEntity> rack(ServerLevel level, BlockPos pos) {
        Entry e = racks.get(pos);
        if (e != null && e.be != null && !e.be.isRemoved() && e.be.getLevel() == level) {
            return Optional.of(e.be);
        }
        Optional<MachineRackBlockEntity> found = lookup(level, pos);
        if (e != null) {
            e.be = found.orElse(null);
        }
        return found;
    }

    private Optional<MachineGroup<BlockPos, ItemKey>> group(BlockPos pos) {
        return Optional.ofNullable(memberOf.get(pos));
    }

    // ---- recipes and what a rack can do ----------------------------------------------------------

    private void resolve(ServerLevel level, RuntimeService service, BlockPos pos) {
        idleVersion++;
        Entry e = racks.get(pos);
        Optional<MachineRackBlockEntity> found = rack(level, pos);
        if (e == null || found.isEmpty()) {
            return;
        }
        MachineRackBlockEntity rack = found.get();
        rack.settleLayout(); // a rack saved before layouts, or a type whose handler changed (DESIGN.md §7.6)
        if (!e.registered || e.sentIdle != rack.draw() || e.sentAutoSleep != rack.autoSleep()) {
            long idle = rack.draw();
            boolean autoSleep = rack.autoSleep();
            service.post(running.host, n -> n.machines().add(pos, idle, autoSleep));
            e.registered = true;
            e.sentIdle = idle;
            e.sentAutoSleep = autoSleep;
        }
        if (e.lend != null) {
            if (resolveLent(level, service, pos, e, rack)) {
                return;
            }
        }
        MachineHandler.Operation op = null;
        MachineHandler.Operation baseOp = null;
        FactoryWork factory = null;
        double energyFactor = 1;
        int maxOps = 0;
        if (rack.server().isEmpty()) {
            e.reason = MachineStatus.NO_SERVER;
        } else if (rack.type().isEmpty()) {
            e.reason = MachineStatus.UNKNOWN_TYPE;
        } else if (group(pos).map(g -> badGroups.contains(g.id())).orElse(false)) {
            e.reason = MachineStatus.BAD_GROUP;
        } else {
            ServerType type = rack.type().get();
            MachineHandler handler = MachineHandlers.get(type.handler()).orElseThrow();
            MachineHandler.Chemicals chemicals = handler.usesChemicals()
                    ? new MachineHandler.Chemicals(rack.tankKey().orElse(null), e.missing.keySet())
                    : MachineHandler.Chemicals.NONE;
            MachineHandler.Fluids fluids = handler.usesFluids()
                    ? new MachineHandler.Fluids(rack.fluidKey().orElse(null), e.missingFluids.keySet())
                    : MachineHandler.Fluids.NONE;
            if (rack.layout().isFactory()) {
                FactoryWork fw = resolveFactory(level, service, pos, e, rack, type, handler, chemicals, fluids);
                factory = fw;
                op = fw.first();
            } else {
            boolean anyInput = false;
            List<List<ItemStack>> arrangements = arrangements(level, pos, rack);
            for (List<ItemStack> inputs : arrangements) {
                anyInput |= inputs.stream().anyMatch(s -> !s.isEmpty());
                op = handler.resolve(type, inputs, rack.selected(), level, chemicals, fluids).orElse(null);
                if (op != null) {
                    break;
                }
            }
            if (op == null && (!chemicals.missing().isEmpty() || !fluids.missing().isEmpty())) {
                // Only recipes whose chemical or fluid the network lacks: show that one and wait for it.
                MachineHandler.Chemicals any = new MachineHandler.Chemicals(chemicals.inTank(), Set.of());
                MachineHandler.Fluids anyFluid = new MachineHandler.Fluids(fluids.inTank(), Set.of());
                for (List<ItemStack> inputs : arrangements) {
                    op = handler.resolve(type, inputs, rack.selected(), level, any, anyFluid).orElse(null);
                    if (op != null) {
                        break;
                    }
                }
            }
            if (op != null) {
                baseOp = op;
                MachineHandler.Upgraded upgraded = handler.upgrade(type, op, rack.upgrades(), false);
                op = upgraded.op();
                energyFactor = upgraded.energyFactor();
            }
            if (op == null) {
                e.reason = anyInput ? MachineStatus.NO_RECIPE : MachineStatus.IDLE; // empty inputs: just idle
            } else {
                if (op.chemical() != null) {
                    tendTank(level, service, pos, e, rack, op.chemical());
                }
                if (op.fluid() != null) {
                    tendFluid(level, service, pos, e, rack, op.fluid());
                }
                flushFluidOut(level, service, pos, e, rack);
                // A batch never runs longer than the tools last (Phase 22): no tools, no work.
                int tools = handler.toolOps(type, rack.upgrades());
                maxOps = Math.min(possibleOps(level, pos, op, -1), tools);
                e.reason = tools <= 0 ? MachineStatus.NO_TOOLS : waitReason(rack, op, maxOps);
            }
            }
        }
        boolean wantsFluid = rack.type().flatMap(t -> MachineHandlers.get(t.handler()))
                .map(MachineHandler::usesFluids).orElse(false);
        if (!wantsFluid && rack.fluidAmount() > 0) {
            returnFluid(level, service, pos, e, rack); // server removed or changed: the fluid goes home
        }
        if (op == null) {
            flushFluidOut(level, service, pos, e, rack); // what is left in the output tank still goes home
        }
        boolean wantsTank = rack.type().flatMap(t -> MachineHandlers.get(t.handler()))
                .map(MachineHandler::usesChemicals).orElse(false);
        if (!wantsTank && rack.tankAmount() > 0) {
            returnTank(level, service, pos, e, rack); // server removed or changed: the chemical goes home
        }
        e.op = op;
        e.baseOp = baseOp;
        e.laneOps = factory == null ? null : factory.ops();
        e.laneBase = factory == null ? null : factory.base();
        e.version++;
        Machines.Work work;
        if (factory != null) {
            work = op == null ? null : new Machines.Work(e.version, factory.lanes(), rack.draw(),
                    Math.round(activeDraw(rack) * factory.energyFactor()));
        } else {
            work = op == null ? null : new Machines.Work(e.version, op.token(), op.duration(), maxOps,
                    rack.draw(), Math.round(activeDraw(rack) * energyFactor));
        }
        service.post(running.host, n -> n.machines().setWork(pos, work));
    }

    /** Why a rack whose operation is {@code op} waits (or IDLE if it can run {@code maxOps > 0}). */
    private MachineStatus waitReason(MachineRackBlockEntity rack, MachineHandler.Operation op, int maxOps) {
        return maxOps > 0 ? MachineStatus.IDLE
                : op.chemical() != null && !holds(rack, op.chemical(), 1) ? MachineStatus.NO_CHEMICAL
                : op.fluid() != null && fluidOf(rack, op.fluid().key()) < op.fluid().amount() ? MachineStatus.NO_FLUID
                : MachineStatus.OUTPUT_FULL;
    }

    // ---- factories (DESIGN.md §7.8) ------------------------------------------------------------------

    /** A factory's lanes for the network, their operations, and the first operation (for the status). */
    private record FactoryWork(List<Machines.Lane> lanes, MachineHandler.Operation[] ops, MachineHandler.Operation[] base,
                               MachineHandler.Operation first, double energyFactor) {
    }

    /**
     * Each lane of a factory runs its own recipe on its own inputs (and the shared ones) into its own
     * outputs. Groups do not share a factory's slots. With auto sort on, the inputs are first spread
     * evenly over the lanes.
     */
    private FactoryWork resolveFactory(ServerLevel level, RuntimeService service, BlockPos pos, Entry e,
                                       MachineRackBlockEntity rack, ServerType type, MachineHandler handler,
                                       MachineHandler.Chemicals chemicals, MachineHandler.Fluids fluids) {
        MachineHandler.Layout layout = rack.layout();
        if (rack.autoSort()) {
            sortLanes(level, sortedWith(level, pos, rack), type, handler);
        }
        boolean parallel = group(pos).map(g -> g.mode() == MachineGroup.Mode.PARALLEL).orElse(false);
        List<MachineHandler.Operation> borrowable = null; // what idle lanes may run from other members' slots
        int borrowTurn = 0;
        List<ItemStack> all = rack.inputs();
        int n = layout.lanes();
        MachineHandler.Operation[] base = new MachineHandler.Operation[n];
        MachineHandler.Operation[] ops = new MachineHandler.Operation[n];
        MachineHandler.Upgrades upgrades = rack.upgrades();
        double energyFactor = 1;
        boolean anyInput = false;
        MachineHandler.Operation first = null;
        for (int lane = 0; lane < n; lane++) {
            List<ItemStack> in = new ArrayList<>();
            for (int i : layout.laneInputs(lane)) {
                in.add(all.get(i));
            }
            boolean laneInput = false;
            for (int i = 0; i < layout.inputs(); i++) {
                laneInput |= !in.get(i).isEmpty();
            }
            anyInput |= laneInput;
            // A lane with nothing of its own does nothing (shared inputs alone make no recipe), unless
            // its Parallel group has work in another member's slots (DESIGN.md §7.8).
            MachineHandler.Operation b = laneInput ? resolveIn(level, rack, type, handler, in, chemicals, fluids) : null;
            if (b == null && parallel) {
                if (borrowable == null) {
                    borrowable = borrowable(level, pos, rack, type, handler, chemicals, fluids);
                }
                if (!borrowable.isEmpty()) {
                    b = borrowable.get(borrowTurn++ % borrowable.size());
                }
            }
            if (b == null) {
                continue;
            }
            MachineHandler.Upgraded u = handler.upgrade(type, b, upgrades, false);
            base[lane] = b;
            ops[lane] = u.op();
            energyFactor = u.energyFactor();
            if (first == null) {
                first = u.op();
            }
        }
        if (first == null) {
            e.reason = anyInput ? MachineStatus.NO_RECIPE : MachineStatus.IDLE;
            return new FactoryWork(List.of(new Machines.Lane(0, 1, 0)), ops, base, null, 1);
        }
        // One tank for every lane, as a Mekanism factory: it follows the first lane's chemical.
        if (first.chemical() != null) {
            tendTank(level, service, pos, e, rack, first.chemical());
        }
        if (first.fluid() != null) {
            tendFluid(level, service, pos, e, rack, first.fluid());
        }
        flushFluidOut(level, service, pos, e, rack);
        List<Machines.Lane> lanes = new ArrayList<>();
        int best = 0;
        for (int lane = 0; lane < n; lane++) {
            MachineHandler.Operation op = ops[lane];
            int max = op == null ? 0 : possibleOps(level, pos, op, lane);
            best = Math.max(best, max);
            lanes.add(op == null ? new Machines.Lane(0, 1, 0) : new Machines.Lane(op.token(), op.duration(), max));
        }
        e.reason = waitReason(rack, first, best);
        return new FactoryWork(lanes, ops, base, first, energyFactor);
    }

    private MachineHandler.Operation resolveIn(ServerLevel level, MachineRackBlockEntity rack, ServerType type,
                                               MachineHandler handler, List<ItemStack> in,
                                               MachineHandler.Chemicals chemicals, MachineHandler.Fluids fluids) {
        MachineHandler.Operation b = handler.resolve(type, in, rack.selected(), level, chemicals, fluids).orElse(null);
        if (b == null && (!chemicals.missing().isEmpty() || !fluids.missing().isEmpty())) {
            b = handler.resolve(type, in, rack.selected(), level,
                    new MachineHandler.Chemicals(chemicals.inTank(), Set.of()),
                    new MachineHandler.Fluids(fluids.inTank(), Set.of())).orElse(null);
        }
        return b;
    }

    /**
     * The different operations the other members of the rack's Parallel group hold inputs for, each
     * once (looked up once per distinct set of inputs): an idle lane takes one of them in turn.
     */
    private List<MachineHandler.Operation> borrowable(ServerLevel level, BlockPos pos, MachineRackBlockEntity rack,
                                                      ServerType type, MachineHandler handler,
                                                      MachineHandler.Chemicals chemicals, MachineHandler.Fluids fluids) {
        Map<List<Object>, MachineHandler.Operation> byInputs = new LinkedHashMap<>();
        Map<Long, MachineHandler.Operation> byToken = new LinkedHashMap<>();
        for (List<ItemStack> other : peerArrangements(level, pos)) {
            List<Object> id = new ArrayList<>();
            boolean any = false;
            for (ItemStack st : other) {
                any |= !st.isEmpty();
                id.add(st.isEmpty() ? "" : List.of(ItemKey.of(st), st.getCount()));
            }
            if (!any || byInputs.containsKey(id)) {
                continue;
            }
            MachineHandler.Operation op = resolveIn(level, rack, type, handler, other, chemicals, fluids);
            byInputs.put(id, op);
            if (op != null) {
                byToken.putIfAbsent(op.token(), op);
            }
        }
        return List.copyOf(byToken.values());
    }

    /** The rack, then the other factories of its Parallel group that sort too: their lanes are spread together. */
    private List<MachineRackBlockEntity> sortedWith(ServerLevel level, BlockPos pos, MachineRackBlockEntity rack) {
        List<MachineRackBlockEntity> out = new ArrayList<>();
        out.add(rack);
        group(pos).filter(g -> g.mode() == MachineGroup.Mode.PARALLEL).ifPresent(g -> {
            for (BlockPos m : g.members()) {
                if (!m.equals(pos) && racks.containsKey(m)) {
                    rack(level, m).filter(r -> r.autoSort() && r.layout().isFactory() && r.layout().inputs() == 1)
                            .ifPresent(out::add);
                }
            }
        });
        return out;
    }

    /**
     * Spreads factory lane inputs evenly (DESIGN.md §7.8), as Mekanism's sorting: each item that has
     * a recipe here is split over the lanes holding it and the empty lanes, the empty ones taken in
     * turn by each such item. Items without a recipe stay where they are. {@code racks}: the factory,
     * then the sorting factories of its Parallel group, whose lanes count as its own. Items only move
     * between these racks' input slots, all in this one main-thread step, so nothing is made or lost.
     */
    private static void sortLanes(ServerLevel level, List<MachineRackBlockEntity> racks, ServerType type, MachineHandler handler) {
        MachineRackBlockEntity rack = racks.get(0);
        if (rack.layout().inputs() != 1) {
            return; // only one input per lane is spread
        }
        List<List<ItemStack>> before = new ArrayList<>();
        List<int[]> where = new ArrayList<>(); // each lane: {rack index, lane}
        List<ItemStack> inputs = new ArrayList<>();
        for (int r = 0; r < racks.size(); r++) {
            List<ItemStack> in = racks.get(r).inputs();
            before.add(in);
            for (int lane = 0; lane < racks.get(r).layout().lanes() && lane < in.size(); lane++) {
                where.add(new int[] {r, lane});
                inputs.add(in.get(lane));
            }
        }
        int n = inputs.size();
        Map<ItemKey, List<Integer>> holders = new LinkedHashMap<>();
        Map<ItemKey, Integer> totals = new HashMap<>();
        Map<ItemKey, ItemStack> samples = new HashMap<>();
        List<Integer> empty = new ArrayList<>();
        for (int lane = 0; lane < n; lane++) {
            ItemStack s = inputs.get(lane);
            if (s.isEmpty()) {
                empty.add(lane);
                continue;
            }
            ItemKey key = ItemKey.of(s);
            if (!samples.containsKey(key)) {
                if (handler.slotFor(type, s, rack.selected(), level).isEmpty()) {
                    continue; // no recipe for it here: left alone
                }
                samples.put(key, s.copyWithCount(1));
            }
            holders.computeIfAbsent(key, k -> new ArrayList<>()).add(lane);
            totals.merge(key, s.getCount(), Integer::sum);
        }
        if (holders.isEmpty()) {
            return;
        }
        List<ItemKey> keys = new ArrayList<>(holders.keySet());
        for (int i = 0; i < empty.size(); i++) {
            holders.get(keys.get(i % keys.size())).add(empty.get(i));
        }
        List<ItemStack> sorted = new ArrayList<>(inputs);
        for (ItemKey key : keys) {
            List<Integer> lanes = holders.get(key);
            lanes.sort(Integer::compare);
            int total = totals.get(key);
            int max = samples.get(key).getMaxStackSize();
            int[] counts = new int[lanes.size()];
            int left = total;
            // Even split, capped at a stack; what a full lane cannot take goes to the next with room.
            for (int round = 0; left > 0 && round < 2; round++) {
                for (int i = 0; i < counts.length && left > 0; i++) {
                    int share = round == 0 ? total / counts.length + (i < total % counts.length ? 1 : 0) : left;
                    int add = Math.min(Math.min(share, left), max - counts[i]);
                    counts[i] += add;
                    left -= add;
                }
            }
            if (left > 0) {
                return; // cannot happen: the items fitted in their lanes before
            }
            for (int i = 0; i < counts.length; i++) {
                sorted.set(lanes.get(i), counts[i] == 0 ? ItemStack.EMPTY : samples.get(key).copyWithCount(counts[i]));
            }
        }
        List<List<ItemStack>> after = new ArrayList<>();
        for (List<ItemStack> in : before) {
            after.add(new ArrayList<>(in));
        }
        boolean[] changed = new boolean[racks.size()];
        for (int i = 0; i < n; i++) {
            if (!ItemStack.matches(sorted.get(i), inputs.get(i))) {
                int[] at = where.get(i);
                after.get(at[0]).set(at[1], sorted.get(i));
                changed[at[0]] = true;
            }
        }
        for (int r = 0; r < racks.size(); r++) {
            if (changed[r]) {
                racks.get(r).rearrangeInputs(after.get(r));
            }
        }
    }

    /**
     * A lent rack runs its job's batch: as many crafts as the batch has left (at most a batch). Returns
     * false if the lend ended (finished, or the rack can no longer run it): the rack then works on its
     * own slots again.
     */
    private boolean resolveLent(ServerLevel level, RuntimeService service, BlockPos pos, Entry e, MachineRackBlockEntity rack) {
        CraftingWork.Lend lend = e.lend;
        boolean fits = rack.type().isPresent() && !group(pos).map(g -> badGroups.contains(g.id())).orElse(false);
        long left = fits ? running.crafting.opsLeft(level, lend) : 0;
        if (left <= 0) {
            e.lend = null;
            if (!fits) {
                running.crafting.lost(level, lend);
            }
            return false;
        }
        int maxOps = (int) Math.min(left, (long) RackmountConfig.MAX_OPS_PER_BATCH.get() * rack.layout().lanes());
        // Upgrades change a lent operation's time, energy and chemical, never its outputs (DESIGN.md §7.7).
        ServerType type = rack.type().get();
        MachineHandler.Upgraded upgraded = MachineHandlers.get(type.handler())
                .map(h -> h.upgrade(type, lend.op(), rack.upgrades(), true))
                .orElse(new MachineHandler.Upgraded(lend.op(), 1));
        // A lent rack needs its tools too, and wears them (Phase 22).
        int tools = MachineHandlers.get(type.handler()).map(h -> h.toolOps(type, rack.upgrades())).orElse(Integer.MAX_VALUE);
        maxOps = Math.min(maxOps, tools);
        MachineHandler.Operation lentOp = upgraded.op();
        e.op = lend.op();
        e.baseOp = null;
        e.laneOps = null;
        e.laneBase = null;
        e.lentOp = lentOp;
        e.reason = tools <= 0 ? MachineStatus.NO_TOOLS : MachineStatus.CRAFTING;
        MachineHandler.ChemicalNeed need = lentOp.chemical();
        if (need != null) {
            tendTank(level, service, pos, e, rack, need);
            maxOps = (int) Math.min(maxOps, tankOf(rack, need.key()) / need.amount());
            if (maxOps == 0) {
                e.reason = MachineStatus.NO_CHEMICAL;
            }
        }
        MachineHandler.FluidAmount fluid = lentOp.fluid();
        if (fluid != null && maxOps > 0) {
            tendFluid(level, service, pos, e, rack, fluid);
            maxOps = (int) Math.min(maxOps, fluidOf(rack, fluid.key()) / fluid.amount());
            if (maxOps == 0) {
                e.reason = MachineStatus.NO_FLUID;
            }
        }
        flushFluidOut(level, service, pos, e, rack);
        MachineHandler.FluidAmount out = lentOp.fluidOutput();
        if (out != null && maxOps > 0) {
            maxOps = (int) Math.min(maxOps, fluidOutRoom(rack, out) / out.amount());
            if (maxOps == 0) {
                e.reason = MachineStatus.OUTPUT_FULL;
            }
        }
        e.version++;
        e.lentUntil = e.version; // a late completion of this work never counts for the rack's own slots
        // A factory runs the job on every lane (DESIGN.md §7.8): the batch is spread over them.
        int lanes = rack.layout().lanes();
        List<Machines.Lane> laneWork = new ArrayList<>();
        for (int i = 0; i < lanes; i++) {
            laneWork.add(new Machines.Lane(lentOp.token(), lentOp.duration(), maxOps / lanes + (i < maxOps % lanes ? 1 : 0)));
        }
        Machines.Work work = new Machines.Work(e.version, laneWork, rack.draw(),
                Math.round(activeDraw(rack) * upgraded.energyFactor()));
        service.post(running.host, n -> n.machines().setWork(pos, work));
        return true;
    }

    // ---- lending racks to crafting jobs ------------------------------------------------------------

    /**
     * What the rack at {@code pos} can run for patterns: its handler, its server type, and every type
     * it can stand in for (DESIGN.md §7.8): same handler, and recipe types it has all of. So a
     * Smelting Factory runs Energized Smelter patterns, and the other way round.
     */
    Set<String> targetsAt(ServerLevel level, BlockPos pos) {
        return rack(level, pos).flatMap(r -> r.typeId().flatMap(id -> r.type().map(t -> targets(id, t)))).orElse(Set.of());
    }

    private Map<ResourceLocation, Set<String>> targetCache = Map.of();
    private int targetCacheVersion = -1;

    private Set<String> targets(ResourceLocation id, ServerType type) {
        if (targetCacheVersion != ServerTypes.version()) {
            targetCache = new HashMap<>();
            targetCacheVersion = ServerTypes.version();
        }
        return targetCache.computeIfAbsent(id, k -> {
            Set<String> out = new LinkedHashSet<>();
            out.add(dev.rackmount.crafting.EncodedPattern.typeTarget(id));
            out.add(dev.rackmount.crafting.EncodedPattern.handlerTarget(type.handler()));
            for (Map.Entry<ResourceLocation, ServerType> other : ServerTypes.all().entrySet()) {
                if (type.standsInFor(other.getValue())) {
                    out.add(dev.rackmount.crafting.EncodedPattern.typeTarget(other.getKey()));
                }
            }
            return Set.copyOf(out);
        });
    }

    Optional<ServerType> serverTypeAt(ServerLevel level, BlockPos pos) {
        return rack(level, pos).flatMap(MachineRackBlockEntity::type);
    }

    /**
     * A powered Machine Rack that offers {@code target} and is idle: not lent, its own slots make no
     * recipe, and its group (if any) is valid.
     */
    /** See {@link #idleVersion}: unchanged means no rack became idle since. */
    long idleVersion() {
        return idleVersion;
    }

    Optional<BlockPos> idleRack(ServerLevel level, String target, dev.rackmount.core.power.PowerSnapshot<BlockPos> power) {
        for (Map.Entry<BlockPos, Entry> me : racks.entrySet()) {
            Entry e = me.getValue();
            BlockPos pos = me.getKey();
            if (e.registered && e.lend == null && e.op == null && e.reason != MachineStatus.BAD_GROUP
                    && !dirty.contains(pos) && power.isPowered(pos) && targetsAt(level, pos).contains(target)) {
                return Optional.of(pos);
            }
        }
        return Optional.empty();
    }

    /** The rack runs the job's batch from the next tick. */
    void lend(BlockPos pos, CraftingWork.Lend lend) {
        Entry e = racks.get(pos);
        if (e != null) {
            e.lend = lend;
            e.lendFrom = e.version + 1; // completions of earlier work never count for this batch
            e.op = lend.op(); // not idle any more, even before it is resolved
            dirty.add(pos);
        }
    }

    /** The job was cancelled (it released its batches itself): its racks go back to their own slots. */
    void dropLends(long jobId) {
        racks.forEach((pos, e) -> {
            if (e.lend != null && e.lend.jobId() == jobId) {
                e.lend = null;
                e.op = null;
                dirty.add(pos);
            }
        });
    }

    // ---- chemical tanks (DESIGN.md §12) -------------------------------------------------------------

    /** How much of {@code key} the rack's tank holds (0 if it holds another chemical). */
    private static long tankOf(MachineRackBlockEntity rack, ChemicalKey key) {
        return rack.tankKey().filter(key::equals).map(k -> rack.tankAmount()).orElse(0L);
    }

    /** Whether the tank holds {@code ops} operations' worth of the chemical. */
    private static boolean holds(MachineRackBlockEntity rack, MachineHandler.ChemicalNeed need, int ops) {
        return tankOf(rack, need.key()) >= need.amount() * ops;
    }

    /**
     * Keeps the tank ready for {@code need}: a different chemical goes back to the network first;
     * below half full (or below one operation) it is topped up. One transfer at a time per rack.
     */
    private void tendTank(ServerLevel level, RuntimeService service, BlockPos pos, Entry e, MachineRackBlockEntity rack,
                          MachineHandler.ChemicalNeed need) {
        if (e.tankBusy) {
            return;
        }
        Optional<ChemicalKey> held = rack.tankKey();
        if (held.isPresent() && !held.get().equals(need.key())) {
            returnTank(level, service, pos, e, rack);
            return;
        }
        long target = Math.max(RackmountConfig.MACHINE_CHEMICAL_TANK_MB.get(), need.amount());
        long have = rack.tankAmount();
        if ((have >= need.amount() && have >= target / 2) || e.missing.containsKey(need.key())) {
            return;
        }
        ChemicalKey key = need.key();
        long want = target - have;
        e.tankBusy = true;
        service.transfer(running.host,
                n -> n.accessibleChemicals().map(st -> StorageOps.extractUpTo(st, key, want)).orElse(0L),
                got -> {
                    e.tankBusy = false;
                    if (got == 0) {
                        e.missing.put(key, level.getGameTime() + RackmountConfig.MACHINE_CHEMICAL_RETRY_TICKS.get());
                    }
                    intoTank(level, service, pos, key, got);
                    dirty.add(pos);
                },
                () -> e.tankBusy = false); // nothing was taken out
    }

    /** Empties the tank into the network; what it does not take goes back into the tank. */
    private void returnTank(ServerLevel level, RuntimeService service, BlockPos pos, Entry e, MachineRackBlockEntity rack) {
        Optional<ChemicalKey> held = rack.tankKey();
        if (e.tankBusy || held.isEmpty()) {
            return;
        }
        ChemicalKey key = held.get();
        long amount = rack.tankAmount();
        rack.setTank(null, 0);
        e.tankBusy = true;
        service.transfer(running.host,
                n -> n.accessibleChemicals().map(st -> StorageOps.insertUpTo(st, key, amount)).orElse(0L),
                stored -> {
                    e.tankBusy = false;
                    intoTank(level, service, pos, key, amount - stored);
                    dirty.add(pos);
                },
                () -> {
                    e.tankBusy = false;
                    intoTank(level, service, pos, key, amount);
                });
    }

    /**
     * Chemical that arrived for (or came back to) the rack at {@code pos}: into its tank, or, if the
     * rack is gone or now holds another chemical, back to the network (logged if even that fails).
     */
    private void intoTank(ServerLevel level, RuntimeService service, BlockPos pos, ChemicalKey key, long amount) {
        if (amount <= 0) {
            return;
        }
        Optional<MachineRackBlockEntity> rack = level.isLoaded(pos) ? rack(level, pos) : Optional.empty();
        if (rack.isPresent() && rack.get().tankKey().map(key::equals).orElse(true)) {
            rack.get().setTank(key, rack.get().tankAmount() + amount);
            return;
        }
        service.transfer(running.host,
                n -> n.accessibleChemicals().map(st -> StorageOps.insertUpTo(st, key, amount)).orElse(0L),
                stored -> {
                    if (stored < amount) {
                        org.slf4j.LoggerFactory.getLogger(MachineWork.class).warn(
                                "Machine Rack at {} is gone and storage is full: lost {} mB of {}", pos, amount - stored, key);
                    }
                },
                () -> org.slf4j.LoggerFactory.getLogger(MachineWork.class).warn(
                        "Machine Rack at {} is gone and the network stopped: lost {} mB of {}", pos, amount, key));
    }

    /** A lent rack finished {@code ops}: takes their chemical from its tank; returns how many it covered. */
    private static int takeLentChemical(ServerLevel level, BlockPos pos, MachineHandler.Operation op, int ops) {
        MachineHandler.ChemicalNeed need = op.chemical();
        if (need == null) {
            return ops;
        }
        Optional<MachineRackBlockEntity> rack = lookup(level, pos);
        if (rack.isEmpty()) {
            return 0;
        }
        long have = tankOf(rack.get(), need.key());
        int covered = (int) Math.min(ops, have / need.amount());
        if (covered > 0) {
            rack.get().setTank(need.key(), have - covered * need.amount());
        }
        return covered;
    }

    // ---- fluid tanks (DESIGN.md §7.3) -------------------------------------------------------------------

    /** How much of {@code key} the rack's fluid tank holds (0 if it holds another fluid). */
    private static long fluidOf(MachineRackBlockEntity rack, FluidKey key) {
        return rack.fluidKey().filter(key::equals).map(k -> rack.fluidAmount()).orElse(0L);
    }

    /** Capacity of the fluid output tank for {@code out}: the config, but always at least one operation. */
    private static long fluidOutCapacity(MachineHandler.FluidAmount out) {
        return Math.max(RackmountConfig.MACHINE_FLUID_OUTPUT_MB.get(), out.amount());
    }

    /** Room for {@code out} in the rack's fluid output tank (0 while it holds another fluid). */
    private static long fluidOutRoom(MachineRackBlockEntity rack, MachineHandler.FluidAmount out) {
        Optional<FluidKey> held = rack.fluidOutKey();
        if (held.isPresent() && !held.get().equals(out.key())) {
            return 0;
        }
        return Math.max(0, fluidOutCapacity(out) - rack.fluidOutAmount());
    }

    /** As {@link #tendTank}, for the fluid tank. */
    private void tendFluid(ServerLevel level, RuntimeService service, BlockPos pos, Entry e, MachineRackBlockEntity rack,
                           MachineHandler.FluidAmount need) {
        if (e.fluidBusy) {
            return;
        }
        Optional<FluidKey> held = rack.fluidKey();
        if (held.isPresent() && !held.get().equals(need.key())) {
            returnFluid(level, service, pos, e, rack);
            return;
        }
        long target = Math.max(RackmountConfig.MACHINE_FLUID_TANK_MB.get(), need.amount());
        long have = rack.fluidAmount();
        if ((have >= need.amount() && have >= target / 2) || e.missingFluids.containsKey(need.key())) {
            return;
        }
        FluidKey key = need.key();
        long want = target - have;
        e.fluidBusy = true;
        service.transfer(running.host,
                n -> n.accessibleFluids().map(st -> StorageOps.extractUpTo(st, key, want)).orElse(0L),
                got -> {
                    e.fluidBusy = false;
                    if (got == 0) {
                        e.missingFluids.put(key, level.getGameTime() + RackmountConfig.MACHINE_FLUID_RETRY_TICKS.get());
                    }
                    intoFluid(level, service, pos, key, got, false);
                    dirty.add(pos);
                },
                () -> e.fluidBusy = false); // nothing was taken out
    }

    /** Empties the fluid tank into the network; what it does not take goes back into the tank. */
    private void returnFluid(ServerLevel level, RuntimeService service, BlockPos pos, Entry e, MachineRackBlockEntity rack) {
        Optional<FluidKey> held = rack.fluidKey();
        if (e.fluidBusy || held.isEmpty()) {
            return;
        }
        FluidKey key = held.get();
        long amount = rack.fluidAmount();
        rack.setFluid(null, 0);
        e.fluidBusy = true;
        service.transfer(running.host,
                n -> n.accessibleFluids().map(st -> StorageOps.insertUpTo(st, key, amount)).orElse(0L),
                stored -> {
                    e.fluidBusy = false;
                    intoFluid(level, service, pos, key, amount - stored, false);
                    if (stored > 0) {
                        dirty.add(pos);
                    }
                },
                () -> {
                    e.fluidBusy = false;
                    intoFluid(level, service, pos, key, amount, false);
                });
    }

    /**
     * Empties the fluid output tank into the network's fluid storage. What storage does not take goes
     * back into the tank, and the rack tries again after {@code fluidRetryTicks}.
     */
    private void flushFluidOut(ServerLevel level, RuntimeService service, BlockPos pos, Entry e, MachineRackBlockEntity rack) {
        Optional<FluidKey> held = rack.fluidOutKey();
        if (e.fluidOutBusy || held.isEmpty() || e.flushRetry >= 0) {
            return;
        }
        FluidKey key = held.get();
        long amount = rack.fluidOutAmount();
        rack.setFluidOut(null, 0);
        e.fluidOutBusy = true;
        service.transfer(running.host,
                n -> n.accessibleFluids().map(st -> StorageOps.insertUpTo(st, key, amount)).orElse(0L),
                stored -> {
                    e.fluidOutBusy = false;
                    intoFluid(level, service, pos, key, amount - stored, true);
                    if (stored < amount) {
                        e.flushRetry = level.getGameTime() + RackmountConfig.MACHINE_FLUID_RETRY_TICKS.get();
                    }
                    if (stored > 0) {
                        dirty.add(pos); // room again: the rack may run
                    }
                },
                () -> {
                    e.fluidOutBusy = false;
                    intoFluid(level, service, pos, key, amount, true);
                });
    }

    /**
     * Fluid that arrived for (or came back to) the rack at {@code pos}: into its fluid tank (or output
     * tank), or, if the rack is gone or that tank now holds another fluid, to the network (logged if
     * even that fails).
     */
    private void intoFluid(ServerLevel level, RuntimeService service, BlockPos pos, FluidKey key, long amount, boolean out) {
        if (amount <= 0) {
            return;
        }
        Optional<MachineRackBlockEntity> rack = level.isLoaded(pos) ? rack(level, pos) : Optional.empty();
        if (rack.isPresent()) {
            MachineRackBlockEntity r = rack.get();
            if (out && r.fluidOutKey().map(key::equals).orElse(true)) {
                r.setFluidOut(key, r.fluidOutAmount() + amount); // may pass capacity: the rack then waits
                return;
            }
            if (!out && r.fluidKey().map(key::equals).orElse(true)) {
                r.setFluid(key, r.fluidAmount() + amount);
                return;
            }
        }
        service.transfer(running.host,
                n -> n.accessibleFluids().map(st -> StorageOps.insertUpTo(st, key, amount)).orElse(0L),
                stored -> {
                    if (stored < amount) {
                        org.slf4j.LoggerFactory.getLogger(MachineWork.class).warn(
                                "Machine Rack at {} has no room for it and storage is full: lost {} mB of {}", pos, amount - stored, key);
                    }
                },
                () -> org.slf4j.LoggerFactory.getLogger(MachineWork.class).warn(
                        "Machine Rack at {} has no room for it and the network stopped: lost {} mB of {}", pos, amount, key));
    }

    /**
     * A lent rack finished {@code ops}: takes their fluid from its tank and puts their fluid output in
     * its output tank; returns how many it covered.
     */
    private static int takeLentFluid(ServerLevel level, BlockPos pos, MachineHandler.Operation op, int ops) {
        MachineHandler.FluidAmount need = op.fluid();
        MachineHandler.FluidAmount out = op.fluidOutput();
        if (need == null && out == null) {
            return ops;
        }
        Optional<MachineRackBlockEntity> found = lookup(level, pos);
        if (found.isEmpty()) {
            return 0;
        }
        MachineRackBlockEntity rack = found.get();
        int covered = ops;
        if (need != null) {
            covered = (int) Math.min(covered, fluidOf(rack, need.key()) / need.amount());
        }
        if (out != null) {
            covered = (int) Math.min(covered, fluidOutRoom(rack, out) / out.amount());
        }
        if (covered > 0) {
            if (need != null) {
                rack.setFluid(need.key(), fluidOf(rack, need.key()) - covered * need.amount());
            }
            if (out != null) {
                rack.setFluidOut(out.key(), rack.fluidOutAmount() + covered * out.amount());
            }
        }
        return covered;
    }

    private static long activeDraw(MachineRackBlockEntity rack) {
        return rack.type().map(t -> Math.round(t.energyPerTick() * RackmountConfig.ENERGY_MULTIPLIER.get())).orElse(0L);
    }

    /** Input slot sets a recipe may come from: its own; in a Parallel group, then each other member's. */
    private List<List<ItemStack>> arrangements(ServerLevel level, BlockPos pos, MachineRackBlockEntity rack) {
        List<List<ItemStack>> out = new ArrayList<>();
        out.add(rack.inputs());
        out.addAll(peerArrangements(level, pos));
        return out;
    }

    /** The other members' input sets in the rack's Parallel group: a factory's lane by lane (DESIGN.md §7.8). */
    private List<List<ItemStack>> peerArrangements(ServerLevel level, BlockPos pos) {
        List<List<ItemStack>> out = new ArrayList<>();
        group(pos).filter(g -> g.mode() == MachineGroup.Mode.PARALLEL).ifPresent(g -> {
            for (BlockPos m : g.members()) {
                if (!m.equals(pos) && racks.containsKey(m)) {
                    rack(level, m).ifPresent(r -> {
                        List<ItemStack> all = r.inputs();
                        for (int[] slice : slices(r.layout())) {
                            out.add(slice == null ? all : pick(all, slice));
                        }
                    });
                }
            }
        });
        return out;
    }

    /** A rack's input slot sets: each lane's (with the shared slots) for a factory, else all (null). */
    private static List<int[]> slices(MachineHandler.Layout layout) {
        if (!layout.isFactory()) {
            return java.util.Collections.singletonList(null);
        }
        List<int[]> out = new ArrayList<>();
        for (int lane = 0; lane < layout.lanes(); lane++) {
            out.add(layout.laneInputs(lane));
        }
        return out;
    }

    private static List<ItemStack> pick(List<ItemStack> all, int[] slice) {
        List<ItemStack> out = new ArrayList<>();
        for (int i : slice) {
            out.add(i < all.size() ? all.get(i) : ItemStack.EMPTY);
        }
        return out;
    }

    /** How many operations in a row the slots allow now (at most the configured batch). */
    private int possibleOps(ServerLevel level, BlockPos pos, MachineHandler.Operation op, int lane) {
        int cap = RackmountConfig.MAX_OPS_PER_BATCH.get();
        Workspace ws = new Workspace(level);
        int ops = 0;
        while (ops < cap && ws.applyOne(pos, op, false, lane)) {
            ops++;
        }
        return ops;
    }

    // ---- applying finished operations -------------------------------------------------------------

    private void apply(ServerLevel level, Machines.Completion<BlockPos> c) {
        Entry e = racks.get(c.rack());
        if (e != null && e.lend != null) {
            if (c.version() >= e.lendFrom && e.lend.op().token() == c.token()) {
                MachineHandler.Operation lentOp = e.lentOp != null && e.lentOp.token() == c.token() ? e.lentOp : e.lend.op();
                Optional<MachineRackBlockEntity> lentRack = rack(level, c.rack());
                Optional<ServerType> lentType = lentRack.flatMap(MachineRackBlockEntity::type);
                Optional<MachineHandler> lentHandler = lentType.flatMap(t -> MachineHandlers.get(t.handler()));
                int ops = c.ops();
                if (lentHandler.isPresent()) {
                    // Tools taken out or worn out while the batch ran: only what they still allow counts.
                    ops = Math.min(ops, lentHandler.get().toolOps(lentType.get(), lentRack.get().upgrades()));
                }
                ops = takeLentFluid(level, c.rack(), lentOp, ops);
                ops = takeLentChemical(level, c.rack(), lentOp, ops);
                if (ops > 0 && lentHandler.isPresent()) {
                    MachineHandler.UpgradeUse worn = lentHandler.get().wear(lentType.get(), ops, lentRack.get().upgrades(), level);
                    if (worn != null) {
                        lentRack.get().replaceUpgrades(worn);
                    }
                }
                if (ops > 0 && running.crafting.finished(level, e.lend, ops) == 0) {
                    e.lend = null;
                    e.op = null;
                }
            }
            dirty.add(c.rack());
            return; // a lent rack's item slots are not touched (only its tools wear)
        }
        if (e == null || e.op == null || c.version() <= e.lentUntil) {
            return; // the rack's recipe changed: the finished progress is dropped, never items
        }
        int lane = e.laneOps == null ? -1 : c.lane();
        MachineHandler.Operation current = lane < 0 ? e.op : lane < e.laneOps.length ? e.laneOps[lane] : null;
        MachineHandler.Operation base = lane < 0 ? e.baseOp : current == null ? null : e.laneBase[lane];
        if (current == null || current.token() != c.token()) {
            return;
        }
        Workspace ws = new Workspace(level);
        Optional<MachineRackBlockEntity> rack = rack(level, c.rack());
        Optional<ServerType> type = rack.flatMap(MachineRackBlockEntity::type);
        Optional<MachineHandler> handler = type.flatMap(t -> MachineHandlers.get(t.handler()));
        // Each operation is worked out with the upgrades as they are now, and wears them in turn
        // (a grinding ball), all in this one step with the items (DESIGN.md §7.7).
        MachineHandler.Upgrades upgrades = rack.map(MachineRackBlockEntity::upgrades).orElse(MachineHandler.Upgrades.NONE);
        boolean upgradesChanged = false;
        int done = 0;
        for (int i = 0; i < c.ops(); i++) {
            MachineHandler.Operation op = current;
            if (base != null && handler.isPresent()) {
                op = handler.get().upgrade(type.get(), base, upgrades, false).op();
            }
            if (handler.isPresent() && handler.get().toolOps(type.get(), upgrades) <= 0) {
                break; // the tools were taken out or wore out: the rest waits for new ones
            }
            if (!ws.applyOne(c.rack(), op, true, lane)) {
                break;
            }
            done++;
            MachineHandler.UpgradeUse use = handler.isPresent() ? handler.get().finished(type.get(), op, 1, upgrades) : null;
            if (use != null) {
                upgrades = new MachineHandler.Upgrades(use.slots(), use.state());
                upgradesChanged = true;
            }
            MachineHandler.UpgradeUse worn = handler.isPresent() ? handler.get().wear(type.get(), 1, upgrades, level) : null;
            if (worn != null) {
                upgrades = new MachineHandler.Upgrades(worn.slots(), worn.state());
                upgradesChanged = true;
            }
        }
        if (done > 0) {
            ws.commit();
            if (upgradesChanged && rack.isPresent()) {
                rack.get().replaceUpgrades(new MachineHandler.UpgradeUse(upgrades.slots(), upgrades.state()));
            }
        }
        dirty.add(c.rack());
        group(c.rack()).ifPresent(g -> g.members().forEach(m -> dirty.add(m)));
    }

    /**
     * Copies of the slots of every rack an operation touches. {@link #applyOne} works on the copies
     * only; {@link #commit} writes the changed racks back.
     */
    private final class Workspace {
        private final ServerLevel level;
        private final Map<BlockPos, List<ItemStack>> inputs = new HashMap<>();
        private final Map<BlockPos, List<ItemStack>> outputs = new HashMap<>();
        /** What is left in the tanks used so far, by rack. */
        private final Map<BlockPos, Long> tanks = new HashMap<>();
        /** What is left in the fluid tanks used so far, by rack. */
        private final Map<BlockPos, Long> fluids = new HashMap<>();
        /** What the fluid output tanks hold so far, by rack. */
        private final Map<BlockPos, MachineHandler.FluidAmount> fluidOuts = new HashMap<>();
        private final Set<BlockPos> touched = new LinkedHashSet<>();

        Workspace(ServerLevel level) {
            this.level = level;
        }

        private List<ItemStack> inputs(BlockPos pos) {
            return inputs.computeIfAbsent(pos, p -> rack(level, p).map(MachineRackBlockEntity::inputs).orElse(null));
        }

        private List<ItemStack> outputs(BlockPos pos) {
            return outputs.computeIfAbsent(pos, p -> rack(level, p).map(MachineRackBlockEntity::outputs).orElse(null));
        }

        /** Copies of every slot list this workspace holds, to undo a failed operation. */
        private Map<BlockPos, List<ItemStack>[]> save() {
            Map<BlockPos, List<ItemStack>[]> s = new HashMap<>();
            Set<BlockPos> all = new HashSet<>(inputs.keySet());
            all.addAll(outputs.keySet());
            for (BlockPos p : all) {
                @SuppressWarnings("unchecked")
                List<ItemStack>[] pair = new List[] {copy(inputs.get(p)), copy(outputs.get(p))};
                s.put(p, pair);
            }
            return s;
        }

        private void restore(Map<BlockPos, List<ItemStack>[]> s, Set<BlockPos> touchedBefore, Map<BlockPos, Long> tanksBefore,
                             Map<BlockPos, Long> fluidsBefore, Map<BlockPos, MachineHandler.FluidAmount> outsBefore) {
            tanks.clear();
            tanks.putAll(tanksBefore);
            fluids.clear();
            fluids.putAll(fluidsBefore);
            fluidOuts.clear();
            fluidOuts.putAll(outsBefore);
            inputs.clear();
            outputs.clear();
            s.forEach((p, pair) -> {
                if (pair[0] != null) {
                    inputs.put(p, pair[0]);
                }
                if (pair[1] != null) {
                    outputs.put(p, pair[1]);
                }
            });
            touched.retainAll(touchedBefore);
        }

        /**
         * One operation at {@code pos}, all or nothing. {@code commitRouting}: advance round-robin turns.
         * {@code lane} >= 0: only that factory lane's inputs (and the shared ones) and outputs, no group
         * sharing (DESIGN.md §7.8).
         */
        boolean applyOne(BlockPos pos, MachineHandler.Operation op, boolean commitRouting, int lane) {
            if (inputs(pos) == null) {
                return false;
            }
            int[] inSlice = null;
            int[] outSlice = null;
            if (lane >= 0) {
                MachineHandler.Layout layout = rack(level, pos).map(MachineRackBlockEntity::layout).orElse(null);
                if (layout == null || lane >= layout.lanes()) {
                    return false;
                }
                inSlice = layout.laneInputs(lane);
                outSlice = layout.laneOutputs(lane);
            }
            Map<BlockPos, List<ItemStack>[]> before = save();
            Set<BlockPos> touchedBefore = new HashSet<>(touched);
            Map<BlockPos, Long> tanksBefore = new HashMap<>(tanks);
            Map<BlockPos, Long> fluidsBefore = new HashMap<>(fluids);
            Map<BlockPos, MachineHandler.FluidAmount> outsBefore = new HashMap<>(fluidOuts);
            Optional<MachineGroup<BlockPos, ItemKey>> g = group(pos);
            boolean parallel = g.map(x -> x.mode() == MachineGroup.Mode.PARALLEL).orElse(false);
            boolean chain = g.map(x -> x.mode() == MachineGroup.Mode.CHAIN).orElse(false);
            // Its own slots (a factory: the lane's) first, then, in a Parallel group, the other
            // members' (a factory's lane by lane) (DESIGN.md §7.5, §7.8).
            List<Slots> from = new ArrayList<>();
            List<Slots> into = new ArrayList<>();
            from.add(new Slots(pos, inSlice));
            into.add(new Slots(pos, outSlice));
            if (parallel) {
                for (BlockPos p : peers(pos, g.get())) {
                    if (!p.equals(pos)) {
                        for (int[] slice : rack(level, p).map(r -> slices(r.layout()))
                                .orElse(java.util.Collections.singletonList(null))) {
                            from.add(new Slots(p, slice));
                        }
                        into.add(new Slots(p, null));
                    }
                }
            }
            for (MachineHandler.Need need : op.needs()) {
                if (!take(from, need)) {
                    restore(before, touchedBefore, tanksBefore, fluidsBefore, outsBefore);
                    return false;
                }
            }
            if (op.chemical() != null && !takeChemical(pos, op.chemical())) {
                restore(before, touchedBefore, tanksBefore, fluidsBefore, outsBefore);
                return false;
            }
            if (op.fluid() != null && !takeFluid(pos, op.fluid())) {
                restore(before, touchedBefore, tanksBefore, fluidsBefore, outsBefore);
                return false;
            }
            if (op.fluidOutput() != null && !putFluid(pos, op.fluidOutput())) {
                restore(before, touchedBefore, tanksBefore, fluidsBefore, outsBefore);
                return false;
            }
            List<ItemStack> outs = new ArrayList<>(op.outputs());
            for (MachineHandler.Chance chance : op.chances()) {
                // Simulations keep room for every byproduct; the real operation rolls for it.
                if (!commitRouting || level.random.nextDouble() < chance.chance()) {
                    outs.add(chance.stack());
                }
            }
            for (ItemStack output : outs) {
                if (output.isEmpty()) {
                    continue;
                }
                boolean placed = (chain && route(pos, g.get(), output.copy(), commitRouting))
                        || placeInOutputs(into, output.copy());
                if (!placed) {
                    restore(before, touchedBefore, tanksBefore, fluidsBefore, outsBefore);
                    return false;
                }
            }
            return true;
        }

        /** Takes one operation's chemical from the tank of the rack at {@code pos}. */
        private boolean takeChemical(BlockPos pos, MachineHandler.ChemicalNeed need) {
            long have = tanks.computeIfAbsent(pos, p -> rack(level, p).map(r -> tankOf(r, need.key())).orElse(0L));
            if (have < need.amount()) {
                return false;
            }
            tanks.put(pos, have - need.amount());
            touched.add(pos);
            return true;
        }

        /** Takes one operation's fluid from the fluid tank of the rack at {@code pos}. */
        private boolean takeFluid(BlockPos pos, MachineHandler.FluidAmount need) {
            long have = fluids.computeIfAbsent(pos, p -> rack(level, p).map(r -> fluidOf(r, need.key())).orElse(0L));
            if (have < need.amount()) {
                return false;
            }
            fluids.put(pos, have - need.amount());
            touched.add(pos);
            return true;
        }

        /** Puts one operation's fluid output into the output tank of the rack at {@code pos}, if it fits. */
        private boolean putFluid(BlockPos pos, MachineHandler.FluidAmount out) {
            MachineHandler.FluidAmount held = fluidOuts.get(pos);
            if (held == null) {
                Optional<MachineRackBlockEntity> r = rack(level, pos);
                if (r.isEmpty()) {
                    return false;
                }
                if (r.get().fluidOutKey().isPresent() && !r.get().fluidOutKey().get().equals(out.key())) {
                    return false;
                }
                long now = r.get().fluidOutAmount();
                if (now + out.amount() > fluidOutCapacity(out)) {
                    return false;
                }
                fluidOuts.put(pos, new MachineHandler.FluidAmount(out.key(), now + out.amount()));
            } else {
                if (!held.key().equals(out.key()) || held.amount() + out.amount() > fluidOutCapacity(out)) {
                    return false;
                }
                fluidOuts.put(pos, new MachineHandler.FluidAmount(out.key(), held.amount() + out.amount()));
            }
            touched.add(pos);
            return true;
        }

        /** Some of a rack's input or output slots: their indices, or null for all. */
        private record Slots(BlockPos pos, int[] slice) {
        }

        /** {@code pos} first, then the other live members of its Parallel group. */
        private List<BlockPos> peers(BlockPos pos, MachineGroup<BlockPos, ItemKey> g) {
            List<BlockPos> out = new ArrayList<>();
            out.add(pos);
            for (BlockPos m : g.members()) {
                if (!m.equals(pos) && racks.containsKey(m) && inputs(m) != null) {
                    out.add(m);
                }
            }
            return out;
        }

        /** Takes one need from {@code from} in order: each a rack and its slots (indices), or null for all. */
        private boolean take(List<Slots> from, MachineHandler.Need need) {
            int left = need.count();
            for (Slots source : from) {
                BlockPos p = source.pos();
                int[] slice = source.slice();
                List<ItemStack> slots = inputs(p);
                if (slots == null) {
                    continue;
                }
                int size = slice == null ? slots.size() : slice.length;
                int first = need.slot() < 0 ? 0 : need.slot();
                int end = need.slot() < 0 ? size : Math.min(size, need.slot() + 1);
                for (int j = first; j < end && left > 0; j++) {
                    int i = slice == null ? j : slice[j];
                    if (i >= slots.size()) {
                        continue;
                    }
                    ItemStack s = slots.get(i);
                    if (!s.isEmpty() && need.key().equals(ItemKey.of(s))) {
                        int n = Math.min(left, s.getCount());
                        s.shrink(n);
                        left -= n;
                        touched.add(p);
                    }
                }
                if (left == 0) {
                    return true;
                }
            }
            return left == 0;
        }

        private boolean placeInOutputs(List<Slots> into, ItemStack stack) {
            for (Slots target : into) {
                BlockPos p = target.pos();
                int[] slice = target.slice();
                List<ItemStack> slots = outputs(p);
                if (slots == null) {
                    continue;
                }
                if (slice == null) {
                    if (insert(slots, stack, -1)) {
                        touched.add(p);
                        return true;
                    }
                    continue;
                }
                // Only the lane's outputs: work on them as their own list, then write them back.
                List<ItemStack> part = new ArrayList<>();
                for (int i : slice) {
                    part.add(i < slots.size() ? slots.get(i) : ItemStack.EMPTY);
                }
                if (insert(part, stack, -1)) {
                    for (int k = 0; k < slice.length; k++) {
                        if (slice[k] < slots.size()) {
                            slots.set(slice[k], part.get(k));
                        }
                    }
                    touched.add(p);
                    return true;
                }
            }
            return false;
        }

        /** Sends {@code stack} along an edge of the Chain if a target takes all of it. */
        private boolean route(BlockPos pos, MachineGroup<BlockPos, ItemKey> g, ItemStack stack, boolean commitRouting) {
            ItemKey key = ItemKey.of(stack);
            List<BlockPos> targets = new ArrayList<>();
            Map<BlockPos, Integer> slotOf = new HashMap<>();
            for (MachineGroup.Edge<BlockPos, ItemKey> e : g.edgesFrom(pos)) {
                if (!e.accepts(key) || !racks.containsKey(e.to()) || inputs(e.to()) == null) {
                    continue;
                }
                Optional<MachineRackBlockEntity> target = rack(level, e.to());
                Optional<Integer> slot = target.flatMap(t -> t.type().flatMap(type -> MachineHandlers.get(type.handler())
                        .flatMap(h -> h.slotFor(type, stack, t.selected(), level))));
                if (slot.isPresent()) {
                    targets.add(e.to());
                    slotOf.put(e.to(), slot.get());
                }
            }
            if (targets.isEmpty()) {
                return false;
            }
            RoundRobin<BlockPos> rr = commitRouting ? roundRobin : copyOfTurns();
            Optional<BlockPos> picked = rr.pick(pos, targets, t -> fits(inputs(t), stack, slotOf.get(t)));
            if (picked.isEmpty()) {
                return false;
            }
            insert(inputs(picked.get()), stack, slotOf.get(picked.get()));
            touched.add(picked.get());
            return true;
        }

        void commit() {
            for (BlockPos p : touched) {
                rack(level, p).ifPresent(r -> {
                    r.replaceInputsAndOutputs(
                            inputs.containsKey(p) ? inputs.get(p) : r.inputs(),
                            outputs.containsKey(p) ? outputs.get(p) : r.outputs());
                    if (tanks.containsKey(p)) {
                        r.setTank(r.tankKey().orElse(null), tanks.get(p));
                    }
                    if (fluids.containsKey(p)) {
                        r.setFluid(r.fluidKey().orElse(null), fluids.get(p));
                    }
                    if (fluidOuts.containsKey(p)) {
                        r.setFluidOut(fluidOuts.get(p).key(), fluidOuts.get(p).amount());
                    }
                });
            }
        }
    }

    /** Simulations must not move the real turns: they use a fresh rotation. */
    private RoundRobin<BlockPos> copyOfTurns() {
        return new RoundRobin<>();
    }

    private static List<ItemStack> copy(List<ItemStack> slots) {
        if (slots == null) {
            return null;
        }
        List<ItemStack> out = new ArrayList<>(slots.size());
        for (ItemStack s : slots) {
            out.add(s.copy());
        }
        return out;
    }

    /** Whether all of {@code stack} fits ({@code slot} -1: any slot). */
    static boolean fits(List<ItemStack> slots, ItemStack stack, int slot) {
        return insert(copy(slots), stack, slot);
    }

    /**
     * Puts all of {@code stack} into {@code slots} (merging first, then empty slots), or changes
     * nothing and returns false. {@code slot} -1: any slot, else only that one.
     */
    static boolean insert(List<ItemStack> slots, ItemStack stack, int slot) {
        int left = stack.getCount();
        int max = stack.getMaxStackSize();
        List<ItemStack> trial = copy(slots);
        int from = slot < 0 ? 0 : slot;
        int to = slot < 0 ? trial.size() : Math.min(trial.size(), slot + 1);
        for (int pass = 0; pass < 2 && left > 0; pass++) {
            for (int i = from; i < to && left > 0; i++) {
                ItemStack s = trial.get(i);
                if (pass == 0 && !s.isEmpty() && ItemStack.isSameItemSameComponents(s, stack)) {
                    int n = Math.min(left, max - s.getCount());
                    if (n > 0) {
                        s.grow(n);
                        left -= n;
                    }
                } else if (pass == 1 && s.isEmpty()) {
                    int n = Math.min(left, max);
                    trial.set(i, stack.copyWithCount(n));
                    left -= n;
                }
            }
        }
        if (left > 0) {
            return false;
        }
        for (int i = 0; i < slots.size(); i++) {
            slots.set(i, trial.get(i));
        }
        return true;
    }

    // ---- what the racks show ----------------------------------------------------------------------

    /**
     * What the rack at {@code pos} shows now, or null if this network does not run it. Worked out when
     * asked (rack screen, Jade) from the network's latest published views, instead of pushed to
     * every rack every few ticks (DESIGN.md §16.6).
     */
    NetworkManager.MachineShown shown(BlockPos pos) {
        Entry e = racks.get(pos);
        if (e == null) {
            return null;
        }
        Machines.View v = link.views().get(pos);
        if (v == null) {
            return new NetworkManager.MachineShown(e.reason, 0);
        }
        MachineStatus status = switch (v.status()) {
            case RUNNING -> e.lend != null ? MachineStatus.CRAFTING : MachineStatus.RUNNING;
            case SLEEPING -> MachineStatus.SLEEPING;
            case WAKING -> MachineStatus.WAKING;
            case NO_POWER -> MachineStatus.NO_POWER;
            case IDLE -> e.reason;
        };
        return new NetworkManager.MachineShown(status, (int) Math.round(v.progress() * 1000),
                v.lanes().stream().map(p -> (int) Math.round(p * 1000)).toList());
    }

    /** The network stopped or the racks left it. */
    static void showOffline(ServerLevel level, Iterable<BlockPos> positions) {
        for (BlockPos pos : positions) {
            if (LoadedBlocks.blockEntity(level, pos) instanceof MachineRackBlockEntity r) {
                r.show(MachineStatus.OFFLINE, 0);
            }
        }
    }

    /** Types of the members, for checking a group (null: no or unknown server). */
    static ResourceLocation typeAt(ServerLevel level, BlockPos pos) {
        return lookup(level, pos).flatMap(MachineRackBlockEntity::typeId).orElse(null);
    }
}
