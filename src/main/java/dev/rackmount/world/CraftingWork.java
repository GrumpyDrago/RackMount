package dev.rackmount.world;

import com.mojang.logging.LogUtils;
import dev.rackmount.config.RackmountConfig;
import dev.rackmount.content.blockentity.ComputeRackBlockEntity;
import dev.rackmount.content.blockentity.PatternRackBlockEntity;
import dev.rackmount.core.crafting.CraftJob;
import dev.rackmount.core.crafting.CraftPlan;
import dev.rackmount.core.crafting.Pattern;
import dev.rackmount.core.crafting.PatternBook;
import dev.rackmount.core.crafting.Planner;
import dev.rackmount.core.network.NodeKind;
import dev.rackmount.core.power.PowerSnapshot;
import dev.rackmount.core.security.Permission;
import dev.rackmount.core.storage.NetworkStorage;
import dev.rackmount.core.storage.StorageTransaction;
import dev.rackmount.crafting.EncodedPattern;
import dev.rackmount.data.ServerType;
import dev.rackmount.processing.MachineHandler;
import dev.rackmount.processing.MachineHandlers;
import dev.rackmount.storage.ItemKey;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;

/**
 * The autocrafting of one running network (DESIGN.md §9). Main thread only (CLAUDE.md rule 1);
 * planning runs on planner threads against immutable snapshots.
 *
 * <ul>
 * <li>Patterns: the valid patterns of the network's powered Pattern Racks, by pattern priority.</li>
 * <li>Requests: a Terminal asks for an item; the network thread copies what storage has, a planner
 * thread plans, the player sees the preview and confirms.</li>
 * <li>Start: everything the plan takes from storage is taken in one transaction (all or nothing)
 * and becomes the job's buffer. If storage changed, the plan is made again once.</li>
 * <li>Running: a job runs on a Compute Rack with a free job slot and enough memory. Its crafts run
 * on idle Machine Racks of the right type, lent to it: the rack spends its time and energy, the
 * items stay with the job ({@link CraftJob}).</li>
 * <li>End: when every craft is done, or the job is cancelled, its items go back to storage (what
 * does not fit is tried again later), then the job is removed.</li>
 * </ul>
 */
public final class CraftingWork {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** What a job shows in a Terminal. */
    enum Status { RUNNING, WAITING_MACHINES, WAITING_COMPUTE, STUCK, RETURNING }

    /** A Machine Rack lent to a job: one batch ({@code claimId}) running {@code op}. */
    record Lend(long jobId, long claimId, MachineHandler.Operation op) {
    }

    /** What this class knows about a job besides its saved state. */
    private static final class JobState {
        BlockPos compute;
        final Map<Long, BlockPos> claims = new HashMap<>();
        boolean returning;
        long nextReturn;
        Status status = Status.WAITING_COMPUTE;
    }

    private final NetworkManager.Running running;
    private final Map<Long, JobState> states = new HashMap<>();
    /** Patterns or Compute Racks changed: read them again. */
    boolean dirty = true;
    private long powerVersion = -1;
    private PatternBook<ItemKey, EncodedPattern> book = PatternBook.empty();
    private Set<String> targets = Set.of();
    /** The network's Compute Racks, found when patterns or racks change (not every tick). */
    private List<BlockPos> computeRacks = List.of();
    /**
     * The same racks with their memory, job slots and power, read in {@link #refresh}: module changes
     * and power changes both mark the work dirty, so per tick no rack is looked up (DESIGN.md §16.6).
     */
    private List<Compute> computeList = List.of();
    /** Running jobs last shown on each rack of {@link #computeList} (-1: not yet). */
    private int[] shownLoad = new int[0];

    private record Compute(BlockPos pos, ComputeRackBlockEntity rack, long memory, int parallel, boolean powered) {
    }
    /**
     * Per target: the machines' idle version and power version when no idle rack was found. Until
     * either changes, no rack of it can have become idle, so the search is skipped (DESIGN.md §16.6).
     */
    private final Map<String, long[]> noIdleRack = new HashMap<>();
    /** What the per-tick job work last ran on ({@link #unchanged}). */
    private long[] workKey = new long[0];
    private long refreshes;
    /** Changes when the craftable items change (Terminals are sent the new list). */
    private int craftablesVersion;
    private long lastSync;

    CraftingWork(NetworkManager.Running running) {
        this.running = running;
    }

    // ---- patterns ----------------------------------------------------------------------------------

    static Pattern<ItemKey, EncodedPattern> pattern(EncodedPattern p, int priority, long order) {
        return new Pattern<>(p.inputCounts(), p.outputCounts(), p.target(), priority, order, p);
    }

    int craftablesVersion() {
        return craftablesVersion;
    }

    Set<ItemKey> craftables() {
        return book.craftable();
    }

    private void refresh(ServerLevel level, PowerSnapshot<BlockPos> power) {
        List<Pattern<ItemKey, EncodedPattern>> patterns = new ArrayList<>();
        Set<String> found = new LinkedHashSet<>();
        List<BlockPos> computes = new ArrayList<>();
        List<Compute> computeInfo = new ArrayList<>();
        long order = 0;
        for (BlockPos pos : running.topology.positions(NodeKind.RACK)) {
            var be = LoadedBlocks.blockEntity(level, pos); // never loads a chunk (§4)
            if (be instanceof PatternRackBlockEntity rack && power.isPowered(pos)) {
                for (EncodedPattern p : rack.patterns()) {
                    patterns.add(pattern(p, rack.patternPriority(), order++));
                }
            } else if (be instanceof ComputeRackBlockEntity rack) {
                computes.add(pos.immutable());
                computeInfo.add(new Compute(pos.immutable(), rack, rack.memory(), rack.parallel(), power.isPowered(pos)));
            }
            found.addAll(running.machines.targetsAt(level, pos));
        }
        computeRacks = List.copyOf(computes);
        computeList = List.copyOf(computeInfo);
        shownLoad = new int[computeList.size()];
        java.util.Arrays.fill(shownLoad, -1);
        Set<ItemKey> before = book.craftable();
        book = new PatternBook<>(patterns);
        targets = Set.copyOf(found);
        if (!before.equals(book.craftable())) {
            craftablesVersion++;
        }
    }

    // ---- per tick ----------------------------------------------------------------------------------

    void tick(ServerLevel level, RuntimeService service, long now) {
        PowerSnapshot<BlockPos> power = running.link.snapshot();
        if (dirty || power.version() != powerVersion) {
            dirty = false;
            powerVersion = power.version();
            refresh(level, power);
            refreshes++;
        }
        CraftingJobs data = CraftingJobs.get(level.getServer());
        List<CraftingJobs.Entry> jobs = data.jobs(running.key);
        if (unchanged(jobs, power)) {
            sync(jobs, now);
            return;
        }
        if (!states.isEmpty()) {
            states.keySet().removeIf(id -> !hasJob(jobs, id));
        }
        assignCompute(jobs);
        for (CraftingJobs.Entry e : jobs) {
            CraftJob<ItemKey, EncodedPattern> job = e.job();
            JobState st = state(job.id());
            if (job.cancelled() || job.finished()) {
                st.status = Status.RETURNING;
                if (job.claimCount() == 0) {
                    returnItems(level, service, e, st, now);
                }
                continue;
            }
            if (st.compute == null) {
                st.status = Status.WAITING_COMPUTE;
                continue;
            }
            dispatch(level, power, data, job, st);
        }
        sync(jobs, now);
    }

    private void sync(List<CraftingJobs.Entry> jobs, long now) {
        if (now - lastSync >= RackmountConfig.JOB_SYNC_TICKS.get()) {
            lastSync = now;
            running.terminals.sendJobs(views(jobs));
        }
    }

    /**
     * True if nothing the per-tick job work depends on changed since its last run: the jobs (ids and
     * versions), power, idle machines and the racks (DESIGN.md §16.6). Then assigning and lending
     * would come to the same result, so they are skipped. Never while a job is being returned
     * (that waits for time to pass). Records the new state otherwise.
     */
    private boolean unchanged(List<CraftingJobs.Entry> jobs, PowerSnapshot<BlockPos> power) {
        int n = 4 + 2 * jobs.size();
        long[] key = workKey.length == n ? workKey : new long[n];
        boolean same = key == workKey;
        long[] head = {power.version(), running.machines.idleVersion(), refreshes, jobs.size()};
        for (int i = 0; i < 4; i++) {
            same &= key[i] == head[i];
            key[i] = head[i];
        }
        boolean returning = false;
        for (int j = 0; j < jobs.size(); j++) {
            CraftJob<ItemKey, EncodedPattern> job = jobs.get(j).job();
            returning |= returning(jobs.get(j));
            same &= key[4 + 2 * j] == job.id() && key[5 + 2 * j] == job.version();
            key[4 + 2 * j] = job.id();
            key[5 + 2 * j] = job.version();
        }
        workKey = key;
        if (returning) {
            workKey = new long[0]; // run again next tick too
            return false;
        }
        return same;
    }

    /**
     * Whether a job is being returned, which waits for time to pass. A job kept only for items whose
     * mod is gone (CraftingJobs.Entry) is not: it has nothing it can return until the mod is back.
     */
    public static boolean returning(CraftingJobs.Entry e) {
        CraftJob<ItemKey, EncodedPattern> job = e.job();
        boolean parked = e.holdsUnreadable() && job.claimCount() == 0 && job.buffer().isEmpty();
        return (job.cancelled() || job.finished()) && !parked;
    }

    private static boolean hasJob(List<CraftingJobs.Entry> jobs, long id) {
        for (CraftingJobs.Entry e : jobs) {
            if (e.job().id() == id) {
                return true;
            }
        }
        return false;
    }

    private JobState state(long id) {
        return states.computeIfAbsent(id, k -> new JobState());
    }

    /** Items a job still handles: what it holds plus what its remaining crafts make. */
    private static long size(CraftJob<ItemKey, EncodedPattern> job) {
        long size = job.heldCount();
        for (CraftJob.Step<ItemKey, EncodedPattern> s : job.steps()) {
            long out = 0;
            for (long v : s.pattern().outputs().values()) {
                out += v;
            }
            size += s.remaining() * out;
        }
        return size;
    }

    /** Powered Compute Racks of the network. */
    private Map<BlockPos, ComputeRackBlockEntity> computes(ServerLevel level, PowerSnapshot<BlockPos> power) {
        Map<BlockPos, ComputeRackBlockEntity> out = new LinkedHashMap<>();
        for (BlockPos pos : computeRacks) {
            if (LoadedBlocks.blockEntity(level, pos) instanceof ComputeRackBlockEntity rack && power.isPowered(pos)) {
                out.put(pos, rack);
            }
        }
        return out;
    }

    /** Keeps each active job on a Compute Rack that can run it, or finds one; shows the load. */
    private void assignCompute(List<CraftingJobs.Entry> jobs) {
        List<Compute> computes = computeList;
        int[] load = new int[computes.size()];
        List<CraftingJobs.Entry> waiting = null;
        for (CraftingJobs.Entry e : jobs) {
            CraftJob<ItemKey, EncodedPattern> job = e.job();
            JobState st = state(job.id());
            if (job.cancelled() || job.finished()) {
                st.compute = null;
                continue;
            }
            int i = st.compute == null ? -1 : indexOf(computes, st.compute);
            Compute c = i < 0 ? null : computes.get(i);
            if (c != null && c.powered() && c.memory() >= size(job) && load[i] < c.parallel()) {
                load[i]++;
            } else {
                st.compute = null;
                if (waiting == null) {
                    waiting = new ArrayList<>();
                }
                waiting.add(e);
            }
        }
        if (waiting != null) {
            for (CraftingJobs.Entry e : waiting) {
                long size = size(e.job());
                for (int i = 0; i < computes.size(); i++) {
                    Compute c = computes.get(i);
                    if (c.powered() && c.memory() >= size && load[i] < c.parallel()) {
                        state(e.job().id()).compute = c.pos();
                        load[i]++;
                        break;
                    }
                }
            }
        }
        for (int i = 0; i < computes.size(); i++) {
            if (load[i] != shownLoad[i] && !computes.get(i).rack().isRemoved()) {
                shownLoad[i] = load[i];
                computes.get(i).rack().setRunningJobs(load[i]);
            }
        }
    }

    private static int indexOf(List<Compute> computes, BlockPos pos) {
        for (int i = 0; i < computes.size(); i++) {
            if (computes.get(i).pos().equals(pos)) {
                return i;
            }
        }
        return -1;
    }

    /** Whether some Compute Rack could take a job of {@code size} now. */
    private boolean computeFor(ServerLevel level, long size) {
        PowerSnapshot<BlockPos> power = running.link.snapshot();
        Map<BlockPos, Integer> load = new HashMap<>();
        for (JobState st : states.values()) {
            if (st.compute != null) {
                load.merge(st.compute, 1, Integer::sum);
            }
        }
        for (Map.Entry<BlockPos, ComputeRackBlockEntity> c : computes(level, power).entrySet()) {
            if (c.getValue().memory() >= size && load.getOrDefault(c.getKey(), 0) < c.getValue().parallel()) {
                return true;
            }
        }
        return false;
    }

    /** Lends idle Machine Racks to the job's steps that can run. */
    private void dispatch(ServerLevel level, PowerSnapshot<BlockPos> power, CraftingJobs data,
                          CraftJob<ItemKey, EncodedPattern> job, JobState st) {
        boolean ran = !st.claims.isEmpty();
        boolean couldRun = false;
        List<CraftJob.Step<ItemKey, EncodedPattern>> steps = job.steps();
        for (int i = 0; i < steps.size(); i++) {
            CraftJob.Step<ItemKey, EncodedPattern> step = steps.get(i);
            if (step.waiting() <= 0) {
                continue;
            }
            EncodedPattern p = step.pattern().data();
            // The step's pattern keeps the inputs and target worked out once (DESIGN.md §16.6).
            String target = step.pattern().target();
            if (job.possible(i, step.pattern().inputs(), 1) > 0) {
                couldRun = true;
            }
            while (step.waiting() > 0) {
                long[] none = noIdleRack.get(target);
                long idle = running.machines.idleVersion();
                if (none != null && none[0] == idle && none[1] == power.version()) {
                    break; // no rack became idle since the last search found none
                }
                Optional<BlockPos> rack = running.machines.idleRack(level, target, power);
                if (rack.isEmpty()) {
                    noIdleRack.put(target, new long[] {idle, power.version()});
                    break;
                }
                Optional<MachineHandler.Operation> op = running.machines.serverTypeAt(level, rack.get())
                        .flatMap(type -> resolve(type, p, level));
                if (op.isEmpty()) {
                    break; // the recipe is gone (datapack change): the job waits, the player may cancel
                }
                Map<ItemKey, Long> per = new LinkedHashMap<>();
                for (MachineHandler.Need n : op.get().needs()) {
                    per.merge(n.key(), (long) n.count(), Long::sum);
                }
                long ops = job.possible(i, per, RackmountConfig.MAX_OPS_PER_BATCH.get());
                if (ops <= 0) {
                    break;
                }
                long claim = job.claim(i, per, ops);
                if (claim == 0) {
                    break;
                }
                st.claims.put(claim, rack.get());
                running.machines.lend(rack.get(), new Lend(job.id(), claim, op.get()));
                data.changed();
                ran = true;
            }
        }
        st.status = ran ? Status.RUNNING : couldRun ? Status.WAITING_MACHINES : Status.STUCK;
    }

    private static Optional<MachineHandler.Operation> resolve(ServerType type, EncodedPattern p, ServerLevel level) {
        return MachineHandlers.get(type.handler())
                .flatMap(h -> h.resolve(type, p.inputSlots(), p.selected().orElse(null), level));
    }

    // ---- lent racks (called by MachineWork) -------------------------------------------------------------

    private Optional<CraftJob<ItemKey, EncodedPattern>> job(ServerLevel level, long id) {
        return CraftingJobs.get(level.getServer()).job(running.key, id).map(CraftingJobs.Entry::job);
    }

    /** Crafts the batch may still finish. */
    long opsLeft(ServerLevel level, Lend lend) {
        return job(level, lend.jobId()).map(j -> j.opsLeft(lend.claimId())).orElse(0L);
    }

    /** {@code ops} crafts of the batch finished. Returns the crafts it may still finish. */
    long finished(ServerLevel level, Lend lend, int ops) {
        Optional<CraftJob<ItemKey, EncodedPattern>> found = job(level, lend.jobId());
        if (found.isEmpty()) {
            return 0;
        }
        CraftJob<ItemKey, EncodedPattern> job = found.get();
        Map<ItemKey, Long> outputs = new LinkedHashMap<>();
        for (var stack : lend.op().outputs()) {
            outputs.merge(ItemKey.of(stack), (long) stack.getCount(), Long::sum);
        }
        job.finish(lend.claimId(), ops, outputs);
        CraftingJobs.get(level.getServer()).changed();
        long left = job.opsLeft(lend.claimId());
        if (left == 0) {
            JobState st = states.get(job.id());
            if (st != null) {
                st.claims.remove(lend.claimId());
            }
        }
        return left;
    }

    /** The rack stopped running the batch (broken, server taken out): its inputs go back to the job. */
    void lost(ServerLevel level, Lend lend) {
        job(level, lend.jobId()).ifPresent(job -> {
            job.release(lend.claimId());
            CraftingJobs.get(level.getServer()).changed();
        });
        JobState st = states.get(lend.jobId());
        if (st != null) {
            st.claims.remove(lend.claimId());
        }
    }

    /** The network stopped: running batches end and their inputs go back to their jobs. */
    void stopped(ServerLevel level) {
        for (CraftingJobs.Entry e : CraftingJobs.get(level.getServer()).jobs(running.key)) {
            for (long claim : e.job().claimIds()) {
                e.job().release(claim);
            }
        }
        CraftingJobs.get(level.getServer()).changed();
        states.clear();
        for (BlockPos pos : running.topology.positions(NodeKind.RACK)) {
            if (LoadedBlocks.blockEntity(level, pos) instanceof ComputeRackBlockEntity rack) {
                rack.setRunningJobs(0);
            }
        }
    }

    // ---- returning items --------------------------------------------------------------------------------

    private void returnItems(ServerLevel level, RuntimeService service, CraftingJobs.Entry e, JobState st, long now) {
        if (st.returning || now < st.nextReturn) {
            return;
        }
        CraftJob<ItemKey, EncodedPattern> job = e.job();
        CraftingJobs data = CraftingJobs.get(level.getServer());
        Map<ItemKey, Long> items = job.takeBuffer();
        if (items.isEmpty()) {
            if (e.holdsUnreadable()) {
                return; // kept until its mod is back and they can be returned (CraftingJobs.Entry)
            }
            data.remove(running.key, job.id());
            states.remove(job.id());
            notify(level, e, job.cancelled() ? "message.rackmount.craft.cancelled" : "message.rackmount.craft.done");
            running.terminals.sendJobs(views(data.jobs(running.key)));
            return;
        }
        data.changed();
        st.returning = true;
        List<ItemKey> keys = List.copyOf(items.keySet());
        service.transfer(running.host, n -> {
            long[] stored = new long[keys.size()];
            Optional<NetworkStorage<ItemKey>> storage = n.accessibleItems();
            for (int i = 0; i < keys.size() && storage.isPresent(); i++) {
                stored[i] = StorageOps.insertUpTo(storage.get(), keys.get(i), items.get(keys.get(i)));
            }
            return stored;
        }, stored -> {
            st.returning = false;
            boolean left = false;
            for (int i = 0; i < keys.size(); i++) {
                long back = items.get(keys.get(i)) - stored[i];
                if (back > 0) {
                    job.putBack(keys.get(i), back);
                    left = true;
                }
            }
            if (left) {
                st.nextReturn = level.getGameTime() + RackmountConfig.JOB_RETURN_RETRY_TICKS.get();
            }
            data.changed();
        }, () -> {
            st.returning = false;
            items.forEach(job::putBack); // nothing was stored
            st.nextReturn = level.getGameTime() + RackmountConfig.JOB_RETURN_RETRY_TICKS.get();
            data.changed();
        });
    }

    private static void notify(ServerLevel level, CraftingJobs.Entry e, String message) {
        if (e.requester == null) {
            return;
        }
        ServerPlayer player = level.getServer().getPlayerList().getPlayer(e.requester);
        if (player != null) {
            player.displayClientMessage(Component.translatable(message, e.job().amount(),
                    e.job().target().toStack(1).getHoverName()), false);
        }
    }

    // ---- requests from Terminals ----------------------------------------------------------------------

    /** Plans {@code amount} of {@code key} for the player; the preview goes to their Terminal. */
    void request(TerminalSession s, ItemKey key, int amount) {
        ServerLevel level = s.player.serverLevel();
        if (NetworkManager.get(level).denied(s.player, s.terminal, Permission.CRAFT)) {
            return;
        }
        int wanted = Math.clamp(amount, 1, RackmountConfig.MAX_CRAFT_REQUEST.get());
        int id = ++s.requestCounter;
        s.plan = null;
        plan(s.player.server, () -> !s.closed && s.requestCounter == id, key, wanted, plan -> preview(s, id, plan), () -> { });
    }

    /**
     * Plans {@code amount} of {@code key} against a snapshot of storage, on a planner thread. Then
     * runs {@code then} on the main thread if {@code wanted} still holds, or {@code failed} if the
     * network stopped or planning threw.
     */
    private void plan(net.minecraft.server.MinecraftServer server, java.util.function.BooleanSupplier wanted, ItemKey key,
                      long amount, java.util.function.Consumer<CraftPlan<ItemKey, EncodedPattern>> then, Runnable failed) {
        PatternBook<ItemKey, EncodedPattern> patterns = book;
        Set<String> available = targets;
        Planner.Limits limits = Planner.Limits.of(RackmountConfig.MAX_PLAN_DEPTH.get(), RackmountConfig.PLAN_TIME_MILLIS.get());
        RuntimeService service = RuntimeService.get(server);
        service.transfer(running.host,
                n -> n.accessibleItems().map(NetworkStorage::availableSnapshot).orElse(Map.of()),
                stock -> Planners.submit(() -> Planner.plan(key, amount, stock, patterns, available, limits))
                        .whenComplete((plan, error) -> service.effect(srv -> {
                            if (error != null) {
                                LOGGER.error("Planning {} x {} failed", amount, key, error);
                                failed.run();
                            } else if (wanted.getAsBoolean()) {
                                then.accept(plan);
                            }
                        })),
                failed);
    }

    private void preview(TerminalSession s, int id, CraftPlan<ItemKey, EncodedPattern> plan) {
        s.plan = plan;
        s.planId = id;
        boolean compute = !plan.startable() || computeFor(s.player.serverLevel(), plan.jobSize());
        running.terminals.sendPreview(s, id, plan, compute);
    }

    /** The player confirmed the preview {@code id}. */
    void start(TerminalSession s, int id) {
        ServerLevel level = s.player.serverLevel();
        if (s.plan == null || s.planId != id || NetworkManager.get(level).denied(s.player, s.terminal, Permission.CRAFT)) {
            return;
        }
        CraftPlan<ItemKey, EncodedPattern> plan = s.plan;
        s.plan = null;
        reserve(s, plan, true);
    }

    private void reserve(TerminalSession s, CraftPlan<ItemKey, EncodedPattern> plan, boolean mayRetry) {
        ServerLevel level = s.player.serverLevel();
        if (!plan.startable()) {
            preview(s, s.requestCounter, plan);
            return;
        }
        if (!computeFor(level, plan.jobSize())) {
            s.player.displayClientMessage(Component.translatable("message.rackmount.craft.no_compute", plan.jobSize()), true);
            return;
        }
        Map<ItemKey, Long> take = plan.fromStorage();
        RuntimeService.get(s.player.server).transfer(running.host,
                n -> n.accessibleItems().map(st -> takeAll(st, take)).orElse(take.isEmpty()),
                ok -> {
                    if (ok) {
                        begin(level, s.player.getUUID(), s.player.getGameProfile().getName(), s.player, plan);
                    } else if (mayRetry) {
                        // Storage changed since the preview: plan once more (DESIGN.md §9.3 step 4).
                        int id = ++s.requestCounter;
                        plan(s.player.server, () -> !s.closed && s.requestCounter == id, plan.target(), plan.amount(),
                                again -> reserve(s, again, false), () -> { });
                    } else {
                        s.player.displayClientMessage(Component.translatable("message.rackmount.craft.changed"), true);
                    }
                },
                () -> s.player.displayClientMessage(Component.translatable("message.rackmount.wireless.not_running"), true));
    }

    /** Network thread: takes every item of the plan out of storage, or none. */
    private static boolean takeAll(NetworkStorage<ItemKey> storage, Map<ItemKey, Long> take) {
        StorageTransaction<ItemKey> tx = storage.begin();
        for (Map.Entry<ItemKey, Long> e : take.entrySet()) {
            if (tx.reserveExtract(e.getKey(), e.getValue()) == null) {
                return false; // the transaction failed: everything it reserved is released
            }
        }
        tx.commit();
        return true;
    }

    /** Starts a job whose items are already out of storage. {@code player}: who to tell, or null. */
    private long begin(ServerLevel level, java.util.UUID requester, String requesterName, ServerPlayer player,
                       CraftPlan<ItemKey, EncodedPattern> plan) {
        CraftingJobs data = CraftingJobs.get(level.getServer());
        long id = data.nextId(running.key);
        data.add(running.key, CraftJob.start(id, plan), requester, requesterName);
        if (player != null) {
            player.displayClientMessage(Component.translatable("message.rackmount.craft.started", plan.amount(),
                    plan.target().toStack(1).getHoverName()), true);
        }
        running.terminals.sendJobs(views(data.jobs(running.key)));
        return id;
    }

    // ---- requests from computers (DESIGN.md §12, CC: Tweaked) ---------------------------------------

    /**
     * Plans {@code amount} of {@code key} and starts it if it can run now, with no preview to
     * confirm. {@code done} runs exactly once, on the main thread. The caller checked CRAFT.
     */
    void computerCraft(ServerLevel level, ItemKey key, long amount, String requesterName,
                       java.util.function.Consumer<ComputerAccess.CraftResult> done) {
        long wanted = Math.clamp(amount, 1, RackmountConfig.MAX_CRAFT_REQUEST.get());
        plan(level.getServer(), () -> true, key, wanted, plan -> startForComputer(level, plan, requesterName, done, true),
                () -> done.accept(ComputerAccess.CraftResult.failed("not_running")));
    }

    private void startForComputer(ServerLevel level, CraftPlan<ItemKey, EncodedPattern> plan, String requesterName,
                                  java.util.function.Consumer<ComputerAccess.CraftResult> done, boolean mayRetry) {
        if (!plan.startable()) {
            done.accept(new ComputerAccess.CraftResult(0, plan.status().name().toLowerCase(java.util.Locale.ROOT), Map.copyOf(plan.missing())));
            return;
        }
        if (!computeFor(level, plan.jobSize())) {
            done.accept(ComputerAccess.CraftResult.failed("no_compute"));
            return;
        }
        Map<ItemKey, Long> take = plan.fromStorage();
        RuntimeService.get(level.getServer()).transfer(running.host,
                n -> n.accessibleItems().map(st -> takeAll(st, take)).orElse(take.isEmpty()),
                ok -> {
                    if (ok) {
                        done.accept(new ComputerAccess.CraftResult(begin(level, null, requesterName, null, plan), null, Map.of()));
                    } else if (mayRetry) {
                        // Storage changed since planning: plan once more (DESIGN.md §9.3 step 4).
                        plan(level.getServer(), () -> true, plan.target(), plan.amount(),
                                again -> startForComputer(level, again, requesterName, done, false),
                                () -> done.accept(ComputerAccess.CraftResult.failed("not_running")));
                    } else {
                        done.accept(ComputerAccess.CraftResult.failed("storage_changed"));
                    }
                },
                () -> done.accept(ComputerAccess.CraftResult.failed("not_running")));
    }

    /** Cancels a job: no more crafts start; running batches end; its items go back to storage. */
    void cancel(TerminalSession s, long jobId) {
        ServerLevel level = s.player.serverLevel();
        if (NetworkManager.get(level).denied(s.player, s.terminal, Permission.CRAFT)) {
            return;
        }
        cancel(level, jobId);
    }

    /**
     * Cancels a job (a Terminal or an admin command): no more crafts start; running batches end;
     * its items go back to storage. False if there is no such job.
     */
    boolean cancel(ServerLevel level, long jobId) {
        Optional<CraftJob<ItemKey, EncodedPattern>> found = job(level, jobId);
        found.ifPresent(job -> {
            running.machines.dropLends(jobId);
            job.cancel();
            JobState st = states.get(jobId);
            if (st != null) {
                st.claims.clear();
            }
            CraftingJobs.get(level.getServer()).changed();
        });
        running.terminals.sendJobs(views(CraftingJobs.get(level.getServer()).jobs(running.key)));
        return found.isPresent();
    }

    // ---- views ----------------------------------------------------------------------------------------

    /** One job in a Terminal's job list. */
    record JobView(long id, ItemKey target, long amount, long done, long total, Status status, String requester) {
    }

    List<JobView> views(List<CraftingJobs.Entry> jobs) {
        List<JobView> out = new ArrayList<>();
        for (CraftingJobs.Entry e : jobs) {
            CraftJob<ItemKey, EncodedPattern> job = e.job();
            Status status = job.cancelled() || job.finished() ? Status.RETURNING
                    : Optional.ofNullable(states.get(job.id())).map(st -> st.status).orElse(Status.WAITING_COMPUTE);
            out.add(new JobView(job.id(), job.target(), job.amount(), job.doneCrafts(), job.totalCrafts(), status,
                    e.requesterName()));
        }
        return out;
    }
}
