package dev.rackmount.world;

import com.mojang.logging.LogUtils;
import dev.rackmount.config.RackmountConfig;
import dev.rackmount.content.block.ControllerBlock;
import dev.rackmount.core.network.NetworkState;
import dev.rackmount.core.network.Topology;
import dev.rackmount.core.runtime.EffectQueue;
import dev.rackmount.core.runtime.NetworkHost;
import dev.rackmount.core.runtime.NetworkRuntime;
import dev.rackmount.core.power.NetworkPower;
import dev.rackmount.core.processing.MachineLink;
import dev.rackmount.core.processing.Machines;
import dev.rackmount.core.power.PowerLink;
import dev.rackmount.core.storage.StorageUnit;
import dev.rackmount.storage.FluidKey;
import dev.rackmount.storage.ItemKey;
import dev.rackmount.storage.StorageKind;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import org.slf4j.Logger;

/**
 * The world bridge to the network threads, one per running server (DESIGN.md §14.2).
 *
 * <p>Main thread only, except {@link #effect} and the check-in queue, which network threads use.
 * The main thread never waits on a network thread, except in {@link #collectSnapshots()} during a
 * save (bounded by {@code saveTimeoutMillis}) and at shutdown.
 */
public final class RuntimeService {

    /** A storage unit handed back by a network thread, with its final contents. */
    private record CheckIn(UUID id, long networkId, Map<?, Long> contents) {
    }

    /** Mounts a unit of one kind in a network's state. */
    @FunctionalInterface
    private interface MountFn<K> {
        boolean mount(RackNetwork network, StorageUnit<K> unit, int priority, BlockPos rack);
    }

    /** A stopped network's final energy. */
    private record EnergyCheckIn(long networkId, long energy) {
    }

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int STATS_WINDOW = 200;
    private static RuntimeService instance;

    private final MinecraftServer server;
    private final NetworkRuntime<RackNetwork> runtime;
    private final EffectQueue<Consumer<MinecraftServer>> effects = new EffectQueue<>();
    private final Queue<CheckIn> checkIns = new ConcurrentLinkedQueue<>();
    private final Queue<EnergyCheckIn> energyCheckIns = new ConcurrentLinkedQueue<>();
    /** Transfers whose result has not been applied yet (waited for before the server stops). */
    private final Set<CompletableFuture<?>> transfers = ConcurrentHashMap.newKeySet();
    /** Which network each running id is, for saving its energy. Main thread only. */
    private final Map<Long, NetworkKey> networkKeys = new HashMap<>();
    private final StorageRegistry registry;
    private long nextNetworkId = 1;

    private final long[] mainNanos = new long[STATS_WINDOW];
    private int statsIndex;
    private long statsCount;

    private RuntimeService(MinecraftServer server) {
        this.server = server;
        int catchUp = RackmountConfig.MAX_CATCH_UP_TICKS.get();
        this.runtime = new NetworkRuntime<>(RackmountConfig.NETWORK_THREADS.get(), catchUp,
                TimeUnit.MILLISECONDS.toNanos(RackmountConfig.NETWORK_POLL_MILLIS.get()),
                TimeUnit.MILLISECONDS.toNanos(RackmountConfig.NETWORK_SLEEP_AFTER_MILLIS.get()), "Rackmount-Network",
                RackNetwork::tick,
                t -> LOGGER.error("Error in a network task", t), System::nanoTime);
        this.registry = StorageRegistry.get(server);
        this.registry.setBeforeSave(this::collectSnapshots);
        LOGGER.info("Rackmount network runtime started with {} threads", runtime.threadCount());
    }

    /** The service of the running server, created on first use. Main thread only. */
    public static RuntimeService get(MinecraftServer server) {
        requireMainThread(server);
        if (instance == null || instance.server != server) {
            instance = new RuntimeService(server);
        }
        return instance;
    }

    /** The running service, or null if none was created for this server. */
    static RuntimeService current(MinecraftServer server) {
        return instance != null && instance.server == server ? instance : null;
    }

    public StorageRegistry registry() {
        return registry;
    }

    // ---- network lifecycle ---------------------------------------------------------------------

    /**
     * Starts a network with the energy it had when it last stopped or was saved (DESIGN.md §6.2).
     * {@code link} carries its Controller energy in and its power snapshots out; {@code machines}
     * carries finished machine operations and rack views out.
     */
    NetworkHost<RackNetwork> startNetwork(Topology<BlockPos> topology, long gameTime, NetworkKey key,
                                                              NetworkPower.Config<BlockPos> power,
                                                              PowerLink<BlockPos> link, MachineLink<BlockPos> machines) {
        long id = nextNetworkId++;
        networkKeys.put(id, key);
        NetworkPower<BlockPos> pool = new NetworkPower<>(registry.networkEnergy(key), power, link);
        return runtime.start(id, new RackNetwork(id, topology, pool, machines), gameTime);
    }

    /** Sleep, speed and view settings for the network's Machine Racks (DESIGN.md §7.4, §11). */
    void configureMachines(NetworkHost<RackNetwork> host, Machines.Settings settings, int viewTicks) {
        runtime.post(host, s -> {
            s.machines().configure(settings);
            s.setMachineViewInterval(viewTicks);
        });
    }

    /**
     * Stops the network after the work already queued for it and returns its storage and energy.
     * Normally called by {@link NetworkManager}; public so tests can stop a network while its
     * terminals are still open (requests sent after this fail and give their items back).
     */
    public CompletableFuture<Void> stopNetwork(NetworkHost<RackNetwork> host) {
        return runtime.stop(host, this::returnEverything);
    }

    void configurePower(NetworkHost<RackNetwork> host, NetworkPower.Config<BlockPos> config) {
        runtime.post(host, s -> s.power().configure(config));
    }

    void removeCapacity(NetworkHost<RackNetwork> host, long amount) {
        runtime.post(host, s -> s.power().removeCapacity(amount));
    }

    void updateTopology(NetworkHost<RackNetwork> host, Topology<BlockPos> topology) {
        runtime.post(host, s -> s.setTopology(topology));
    }

    void tick(NetworkHost<RackNetwork> host, long gameTime) {
        runtime.tick(host, gameTime);
    }

    /** Runs {@code command} on the network's thread. */
    public void post(NetworkHost<RackNetwork> host, Consumer<RackNetwork> command) {
        runtime.post(host, command);
    }

    /** Runs {@code query} on the network's thread. Do not wait for it on the main thread. */
    public <T> CompletableFuture<T> query(NetworkHost<RackNetwork> host,
                                          Function<RackNetwork, T> query) {
        return runtime.query(host, query);
    }

    public CompletableFuture<long[]> tickStats(NetworkHost<RackNetwork> host) {
        return runtime.tickStats(host);
    }

    // ---- storage units -------------------------------------------------------------------------

    /** Mounts an item unit without a rack (tests, tools). True if mounted. */
    public boolean mount(NetworkHost<RackNetwork> host, UUID id, long capacity, int typeLimit, int priority) {
        return mount(host, id, StorageKind.ITEM, capacity, typeLimit, priority, null, null) == StorageRegistry.Status.OK;
    }

    /**
     * Mounts storage unit {@code id} in a network, in {@code rack} (null: no rack). Refused, changing
     * nothing, if the registry will not check it out: another rack holds it, it is still being
     * returned, or the id is of the other kind (DESIGN.md §8.2). With a {@code supply} key (of
     * {@code kind}) it mounts an infinite unit of that key, which has no contents: it checks in empty.
     */
    public StorageRegistry.Status mount(NetworkHost<RackNetwork> host, UUID id, StorageKind<?> kind, long capacity,
                                        int typeLimit, int priority, BlockPos rack, Object supply) {
        if (kind == StorageKind.FLUID) {
            return mount(host, id, StorageKind.FLUID, capacity, typeLimit, priority, rack, supply, RackNetwork::mountFluids);
        }
        if (kind == StorageKind.CHEMICAL) {
            return mount(host, id, StorageKind.CHEMICAL, capacity, typeLimit, priority, rack, supply, RackNetwork::mountChemicals);
        }
        return mount(host, id, StorageKind.ITEM, capacity, typeLimit, priority, rack, supply, RackNetwork::mountItems);
    }

    @SuppressWarnings("unchecked")
    private <K> StorageRegistry.Status mount(NetworkHost<RackNetwork> host, UUID id, StorageKind<K> kind, long capacity,
                                             int typeLimit, int priority, BlockPos rack, Object supply, MountFn<K> mountFn) {
        StorageRegistry.CheckOut<K> out = registry.checkOut(id, kind, host.id());
        if (out.status() != StorageRegistry.Status.OK) {
            return out.status();
        }
        Map<K, Long> start = out.contents();
        BlockPos at = rack == null ? null : rack.immutable();
        runtime.post(host, s -> {
            StorageUnit<K> unit = supply != null ? StorageUnit.infinite(id, (K) supply)
                    : StorageUnit.restore(id, capacity, typeLimit, start);
            if (!mountFn.mount(s, unit, priority, at)) {
                // Cannot happen while check-out is exclusive; hand it straight back if it does.
                checkIns.add(new CheckIn(id, s.id(), start));
            }
        });
        return StorageRegistry.Status.OK;
    }

    public void unmount(NetworkHost<RackNetwork> host, UUID id) {
        runtime.post(host, s -> {
            s.unmountItems(id).ifPresent(u -> checkIns.add(new CheckIn(u.id(), s.id(), u.contents())));
            s.unmountFluids(id).ifPresent(u -> checkIns.add(new CheckIn(u.id(), s.id(), u.contents())));
            s.unmountChemicals(id).ifPresent(u -> checkIns.add(new CheckIn(u.id(), s.id(), u.contents())));
        });
    }

    /** A mounted unit moved to another rack of the same network, or its storage priority changed. */
    void updateUnit(NetworkHost<RackNetwork> host, UUID id, BlockPos rack, int priority) {
        BlockPos at = rack.immutable();
        runtime.post(host, s -> s.updateUnit(id, at, priority));
    }

    /**
     * Runs {@code work} on the network's thread and then {@code done} with its result on the main
     * thread, or {@code failed} if the network stopped first or {@code work} threw. Use it for
     * anything that moves items between the network and the world: exactly one of the two callbacks
     * runs, so whatever is in transit always lands somewhere.
     */
    public <T> void transfer(NetworkHost<RackNetwork> host, Function<RackNetwork, T> work, Consumer<T> done, Runnable failed) {
        CompletableFuture<T> result = runtime.query(host, work);
        transfers.add(result.whenComplete((value, error) -> effects.add(server -> {
            if (error == null) {
                done.accept(value);
            } else {
                if (!(error instanceof NetworkRuntime.StoppedException)) {
                    LOGGER.error("Transfer on network {} failed; returning what was in transit", host.id(), error);
                }
                failed.run();
            }
        })));
    }
    /**
     * GameTest runs only (system property {@code rackmount.gametest.pace}): the GameTest server does
     * not wait between ticks, so without this the main thread runs far ahead of the network threads
     * and they drop catch-up ticks (DESIGN.md §7.4, §16.2). Called after the tick's measured work,
     * so it never shows in {@link #mainThreadNanos()}. Waits at most {@code maxMillis}.
     */
    void paceForTests(long maxMillis) {
        settleNetworkThreads(TimeUnit.MILLISECONDS.toNanos(maxMillis));
    }

    /**
     * Tests and the benchmark, between ticks: lets every network thread run what it has queued now (on
     * a real server it would within {@code networkPollMillis} of the 50 ms between ticks) and waits for
     * them, at most {@code maxNanos}. True if they all finished.
     */
    public boolean settleNetworkThreads(long maxNanos) {
        long deadline = System.nanoTime() + maxNanos;
        runtime.wakeAll();
        while (runtime.busyWorkers() > 0) {
            if (System.nanoTime() >= deadline) {
                return false;
            }
            java.util.concurrent.locks.LockSupport.parkNanos(20_000);
        }
        return true;
    }

    /** On the network's thread, as it stops: hand back its storage and report its energy. */
    private void returnEverything(RackNetwork s) {
        returnAllUnits(s);
        s.power().collectInbox();
        energyCheckIns.add(new EnergyCheckIn(s.id(), s.power().stored()));
    }

    /** On the network's thread: hand every mounted unit back (network stopping). */
    private void returnAllUnits(RackNetwork s) {
        for (StorageUnit<ItemKey> unit : s.items().units()) {
            s.unmountItems(unit.id()).ifPresent(u -> checkIns.add(new CheckIn(u.id(), s.id(), u.contents())));
        }
        for (StorageUnit<FluidKey> unit : s.fluids().units()) {
            s.unmountFluids(unit.id()).ifPresent(u -> checkIns.add(new CheckIn(u.id(), s.id(), u.contents())));
        }
        for (StorageUnit<dev.rackmount.storage.ChemicalKey> unit : s.chemicals().units()) {
            s.unmountChemicals(unit.id()).ifPresent(u -> checkIns.add(new CheckIn(u.id(), s.id(), u.contents())));
        }
    }

    private void drainCheckIns() {
        CheckIn c;
        while ((c = checkIns.poll()) != null) {
            registry.checkIn(c.id(), c.networkId(), c.contents());
        }
        EnergyCheckIn e;
        while ((e = energyCheckIns.poll()) != null) {
            NetworkKey key = networkKeys.remove(e.networkId());
            if (key == null) {
                continue;
            }
            if (controllerGone(key)) {
                registry.removeNetwork(key); // Controller broken: its energy is lost
            } else {
                registry.setNetworkEnergy(key, e.energy()); // unloaded or in conflict: kept
            }
        }
    }

    private boolean controllerGone(NetworkKey key) {
        ServerLevel level = server.getLevel(key.dimension());
        return level != null && level.isLoaded(key.controller())
                && !(level.getBlockState(key.controller()).getBlock() instanceof ControllerBlock);
    }

    // ---- network → main ------------------------------------------------------------------------

    /** Any thread: queue something to do to the world on the main thread. */
    public void effect(Consumer<MinecraftServer> effect) {
        effects.add(effect);
    }

    /** End of each server tick, after all networks were ticked. */
    void endOfTick(long startNanos) {
        drainCheckIns();
        transfers.removeIf(CompletableFuture::isDone);
        long budget = TimeUnit.MICROSECONDS.toNanos(RackmountConfig.EFFECT_BUDGET_MICROS.get());
        effects.drain(budget, e -> e.accept(server), System::nanoTime);
        if (registry.anyCheckedOut()) {
            registry.setDirty(); // mounted contents may have changed; save() snapshots them
        }
        recordMainThreadTime(System.nanoTime() - startNanos);
    }

    // ---- saving --------------------------------------------------------------------------------

    /**
     * Called from {@link StorageRegistry#save} right before it is written: every network snapshots
     * all it persists at one instant (DESIGN.md §14.2). Waits at most {@code saveTimeoutMillis} in
     * total; a network that does not answer keeps its previous snapshot.
     */
    void collectSnapshots() {
        if (!server.isSameThread()) {
            LOGGER.warn("Rackmount storage saved off the main thread; using previous snapshots");
            return;
        }
        List<NetworkHost<RackNetwork>> hosts = new ArrayList<>();
        for (NetworkManager m : NetworkManager.all()) {
            for (NetworkManager.Running r : m.running()) {
                hosts.add(r.host);
            }
        }
        List<CompletableFuture<NetworkState.Snapshot<ItemKey, FluidKey, dev.rackmount.storage.ChemicalKey>>> futures = new ArrayList<>();
        for (var host : hosts) {
            futures.add(runtime.query(host, RackNetwork::snapshot));
        }
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(RackmountConfig.SAVE_TIMEOUT_MILLIS.get());
        int late = 0;
        for (int i = 0; i < futures.size(); i++) {
            try {
                long left = Math.max(0, deadline - System.nanoTime());
                NetworkState.Snapshot<ItemKey, FluidKey, dev.rackmount.storage.ChemicalKey> snap = futures.get(i).get(left, TimeUnit.NANOSECONDS);
                registry.applySnapshot(snap.networkId(), snap.itemUnits());
                registry.applySnapshot(snap.networkId(), snap.fluidUnits());
                registry.applySnapshot(snap.networkId(), snap.chemicalUnits());
                NetworkKey key = networkKeys.get(snap.networkId());
                if (key != null) {
                    registry.setNetworkEnergy(key, snap.energy());
                }
            } catch (TimeoutException e) {
                late++;
            } catch (ExecutionException e) {
                if (!(e.getCause() instanceof NetworkRuntime.StoppedException)) {
                    LOGGER.error("Snapshot of network {} failed", hosts.get(i).id(), e.getCause());
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        if (late > 0) {
            LOGGER.warn("{} Rackmount networks did not snapshot within {} ms; saved their previous snapshot",
                    late, RackmountConfig.SAVE_TIMEOUT_MILLIS.get());
        }
        // Units handed back before the snapshots (stopped networks) are newer than any snapshot.
        drainCheckIns();
    }

    // ---- shutdown ------------------------------------------------------------------------------

    /**
     * Before the final save (players are still online): let transfers in progress finish (bounded
     * by {@code shutdownTimeoutMillis}), then apply everything networks asked of the world, so no
     * item is left in transit.
     */
    static void beforeServerStop(MinecraftServer server) {
        if (instance != null && instance.server == server) {
            instance.awaitTransfers();
            instance.effects.drainAll(e -> e.accept(server));
            instance.drainCheckIns();
        }
    }

    private void awaitTransfers() {
        CompletableFuture<?>[] pending = transfers.toArray(new CompletableFuture<?>[0]);
        if (pending.length == 0) {
            return;
        }
        try {
            CompletableFuture.allOf(pending).get(RackmountConfig.SHUTDOWN_TIMEOUT_MILLIS.get(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            LOGGER.warn("{} Rackmount transfers did not finish before the server stopped", pending.length);
        } catch (ExecutionException e) {
            // each transfer already handles its own failure
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** After the final save: stop every network and the threads. */
    static void shutdown(MinecraftServer server) {
        if (instance == null || instance.server != server) {
            return;
        }
        RuntimeService s = instance;
        instance = null;
        for (NetworkManager m : NetworkManager.all()) {
            for (NetworkManager.Running r : m.running()) {
                s.runtime.stop(r.host, s::returnEverything);
            }
        }
        if (!s.runtime.shutdown(RackmountConfig.SHUTDOWN_TIMEOUT_MILLIS.get())) {
            LOGGER.warn("Rackmount network threads did not stop within {} ms", RackmountConfig.SHUTDOWN_TIMEOUT_MILLIS.get());
        }
        s.drainCheckIns();
        s.energyCheckIns.clear(); // after the final save; the save's snapshot already has this energy
        LOGGER.info("Rackmount network runtime stopped");
    }

    // ---- diagnostics ---------------------------------------------------------------------------

    private void recordMainThreadTime(long nanos) {
        mainNanos[statsIndex] = nanos;
        statsIndex = (statsIndex + 1) % STATS_WINDOW;
        statsCount++;
    }

    /** Rackmount's main-thread time per tick over the last {@value #STATS_WINDOW} ticks: {max, mean} in ns. */
    public long[] mainThreadNanos() {
        int n = (int) Math.min(statsCount, STATS_WINDOW);
        long max = 0;
        long sum = 0;
        for (int i = 0; i < n; i++) {
            max = Math.max(max, mainNanos[i]);
            sum += mainNanos[i];
        }
        return new long[] {max, n == 0 ? 0 : sum / n};
    }

    /** Starts a new measurement window for {@link #mainThreadNanos()} (tests, diagnostics). */
    public void resetMainThreadStats() {
        java.util.Arrays.fill(mainNanos, 0);
        statsIndex = 0;
        statsCount = 0;
    }

    public int threadCount() {
        return runtime.threadCount();
    }

    /** A network's latest published tick statistics (never blocks). */
    public dev.rackmount.core.runtime.TickStats stats(NetworkHost<RackNetwork> host) {
        return runtime.stats(host);
    }

    /** Tasks waiting on all network threads. */
    public int queuedTasks() {
        return runtime.queuedTasks();
    }

    private static void requireMainThread(MinecraftServer server) {
        if (!server.isSameThread()) {
            throw new IllegalStateException("RuntimeService may only be used on the server thread");
        }
    }
}
