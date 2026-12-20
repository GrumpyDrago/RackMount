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
import dev.rackmount.core.power.PowerLink;
import dev.rackmount.core.storage.StorageUnit;
import dev.rackmount.storage.ItemKey;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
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
    private record CheckIn(UUID id, long networkId, Map<ItemKey, Long> contents) {
    }

    /** A stopped network's final energy. */
    private record EnergyCheckIn(long networkId, long energy) {
    }

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int STATS_WINDOW = 200;
    private static RuntimeService instance;

    private final MinecraftServer server;
    private final NetworkRuntime<NetworkState<ItemKey, BlockPos>> runtime;
    private final EffectQueue<Consumer<MinecraftServer>> effects = new EffectQueue<>();
    private final Queue<CheckIn> checkIns = new ConcurrentLinkedQueue<>();
    private final Queue<EnergyCheckIn> energyCheckIns = new ConcurrentLinkedQueue<>();
    /** Which network each running id is, for saving its energy. Main thread only. */
    private final Map<Long, NetworkKey> networkKeys = new HashMap<>();
    private final StorageRegistry registry;
    private long nextNetworkId = 1;

    private final long[] mainNanos = new long[STATS_WINDOW];
    private int statsIndex;
    private long statsCount;

    private RuntimeService(MinecraftServer server) {
        this.server = server;
        this.runtime = new NetworkRuntime<>(RackmountConfig.NETWORK_THREADS.get(),
                RackmountConfig.MAX_CATCH_UP_TICKS.get(), "Rackmount-Network",
                NetworkState::tick,
                t -> LOGGER.error("Error in a network task", t));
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
     * {@code link} carries its Controller energy in and its power snapshots out.
     */
    NetworkHost<NetworkState<ItemKey, BlockPos>> startNetwork(Topology<BlockPos> topology, long gameTime, NetworkKey key,
                                                              NetworkPower.Config<BlockPos> power,
                                                              PowerLink<BlockPos> link) {
        long id = nextNetworkId++;
        networkKeys.put(id, key);
        NetworkPower<BlockPos> pool = new NetworkPower<>(registry.networkEnergy(key), power, link);
        return runtime.start(id, new NetworkState<>(id, topology, pool), gameTime);
    }

    CompletableFuture<Void> stopNetwork(NetworkHost<NetworkState<ItemKey, BlockPos>> host) {
        return runtime.stop(host, this::returnEverything);
    }

    void configurePower(NetworkHost<NetworkState<ItemKey, BlockPos>> host, NetworkPower.Config<BlockPos> config) {
        runtime.post(host, s -> s.power().configure(config));
    }

    void removeCapacity(NetworkHost<NetworkState<ItemKey, BlockPos>> host, long amount) {
        runtime.post(host, s -> s.power().removeCapacity(amount));
    }

    void updateTopology(NetworkHost<NetworkState<ItemKey, BlockPos>> host, Topology<BlockPos> topology) {
        runtime.post(host, s -> s.setTopology(topology));
    }

    void tick(NetworkHost<NetworkState<ItemKey, BlockPos>> host, long gameTime) {
        runtime.tick(host, gameTime);
    }

    /** Runs {@code command} on the network's thread. */
    public void post(NetworkHost<NetworkState<ItemKey, BlockPos>> host, Consumer<NetworkState<ItemKey, BlockPos>> command) {
        runtime.post(host, command);
    }

    /** Runs {@code query} on the network's thread. Do not wait for it on the main thread. */
    public <T> CompletableFuture<T> query(NetworkHost<NetworkState<ItemKey, BlockPos>> host,
                                          java.util.function.Function<NetworkState<ItemKey, BlockPos>, T> query) {
        return runtime.query(host, query);
    }

    public CompletableFuture<long[]> tickStats(NetworkHost<NetworkState<ItemKey, BlockPos>> host) {
        return runtime.tickStats(host);
    }

    // ---- storage units -------------------------------------------------------------------------

    /**
     * Mounts storage unit {@code id} in a network. Returns false if another network has it mounted
     * (ID conflict, DESIGN.md §8.2).
     */
    public boolean mount(NetworkHost<NetworkState<ItemKey, BlockPos>> host, UUID id, long capacity, int typeLimit, int priority) {
        var contents = registry.checkOut(id, host.id());
        if (contents.isEmpty()) {
            return false;
        }
        Map<ItemKey, Long> start = contents.get();
        runtime.post(host, s -> {
            StorageUnit<ItemKey> unit = StorageUnit.restore(id, capacity, typeLimit, start);
            if (!s.items().mount(unit, priority)) {
                checkIns.add(new CheckIn(id, s.id(), start));
            }
        });
        return true;
    }

    public void unmount(NetworkHost<NetworkState<ItemKey, BlockPos>> host, UUID id) {
        runtime.post(host, s -> s.items().unmount(id)
                .ifPresent(u -> checkIns.add(new CheckIn(u.id(), s.id(), u.contents()))));
    }

    /** On the network's thread, as it stops: hand back its storage and report its energy. */
    private void returnEverything(NetworkState<ItemKey, BlockPos> s) {
        returnAllUnits(s);
        s.power().collectInbox();
        energyCheckIns.add(new EnergyCheckIn(s.id(), s.power().stored()));
    }

    /** On the network's thread: hand every mounted unit back (network stopping). */
    private void returnAllUnits(NetworkState<ItemKey, BlockPos> s) {
        for (StorageUnit<ItemKey> unit : s.items().units()) {
            s.items().unmount(unit.id()).ifPresent(u -> checkIns.add(new CheckIn(u.id(), s.id(), u.contents())));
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
        List<NetworkHost<NetworkState<ItemKey, BlockPos>>> hosts = new ArrayList<>();
        for (NetworkManager m : NetworkManager.all()) {
            for (NetworkManager.Running r : m.running()) {
                hosts.add(r.host);
            }
        }
        List<CompletableFuture<NetworkState.Snapshot<ItemKey>>> futures = new ArrayList<>();
        for (var host : hosts) {
            futures.add(runtime.query(host, NetworkState::snapshot));
        }
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(RackmountConfig.SAVE_TIMEOUT_MILLIS.get());
        int late = 0;
        for (int i = 0; i < futures.size(); i++) {
            try {
                long left = Math.max(0, deadline - System.nanoTime());
                NetworkState.Snapshot<ItemKey> snap = futures.get(i).get(left, TimeUnit.NANOSECONDS);
                registry.applySnapshot(snap.networkId(), snap.unitContents());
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

    /** Before the final save: apply everything networks already asked of the world. */
    static void beforeServerStop(MinecraftServer server) {
        if (instance != null && instance.server == server) {
            instance.effects.drainAll(e -> e.accept(server));
            instance.drainCheckIns();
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

    private static void requireMainThread(MinecraftServer server) {
        if (!server.isSameThread()) {
            throw new IllegalStateException("RuntimeService may only be used on the server thread");
        }
    }
}
