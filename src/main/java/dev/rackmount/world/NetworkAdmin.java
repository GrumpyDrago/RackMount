package dev.rackmount.world;

import dev.rackmount.core.network.NetworkIndex;
import dev.rackmount.core.network.NodeKind;
import dev.rackmount.core.network.PortBudget;
import dev.rackmount.core.network.Topology;
import dev.rackmount.core.power.PowerSnapshot;
import dev.rackmount.core.runtime.TickStats;
import dev.rackmount.core.storage.NetworkStorage;
import dev.rackmount.core.storage.StorageUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;

/**
 * What admin commands and the profiler see of every network (DESIGN.md §16.5). Main thread only;
 * a network's storage totals are asked of its thread and come back as an effect.
 */
public final class NetworkAdmin {

    /**
     * One network.
     *
     * @param id            its runtime id (what commands name it by), or 0 if it does not run
     * @param controller    its Controller, or null if it has none or several
     * @param origin        a block of it (for networks without a Controller)
     * @param portsUsed     ports its enabled racks use
     * @param portsCapacity ports it has
     * @param cost          energy it took in its last tick (FE/t)
     * @param mainMeanNanos main-thread time spent on it per tick, mean over the last ticks
     * @param ticks         its thread's tick statistics
     */
    public record Summary(ResourceKey<Level> dimension, long id, BlockPos controller, BlockPos origin,
                          Topology.Status status, int size, int racks, long portsUsed, long portsCapacity,
                          int disabledRacks, long cost, boolean online, long stored, long capacity,
                          long mainMeanNanos, long mainPeakNanos, TickStats ticks, String thread) {

        public boolean running() {
            return id != 0;
        }
    }

    /** Main-thread facts about one running network for {@code /rackmount network <id> info}. */
    public record Details(Summary summary, Map<NodeKind, Integer> blocks, int machines, int storageUnits,
                          int terminals, int jobs, int interfaceTransfers) {
    }

    /** One crafting job, as a Terminal lists it. */
    public record Job(long id, dev.rackmount.storage.ItemKey target, long amount, long done, long total, String status,
                      String requester) {
    }

    /** Its storage, as its thread sees it. */
    public record Storage(int itemUnits, int itemTypes, long items, int fluidUnits, int fluidTypes, long fluidMb,
                          int chemicalUnits, int chemicalTypes, long chemicalMb, int reservations) {
    }

    private NetworkAdmin() {
    }

    /** Every network of every loaded level: running ones by id first, then the others. */
    public static List<Summary> summaries(MinecraftServer server) {
        requireMainThread(server);
        RuntimeService service = RuntimeService.current(server);
        List<Summary> out = new ArrayList<>();
        for (NetworkManager m : NetworkManager.all()) {
            for (NetworkIndex.Network<BlockPos> n : m.networks()) {
                out.add(summary(m, n, service));
            }
        }
        out.sort(Comparator.comparing((Summary s) -> !s.running()).thenComparingLong(Summary::id)
                .thenComparing(s -> s.dimension().location().toString()).thenComparing(Summary::origin));
        return out;
    }

    /** The network a block at {@code pos} belongs to, running or not. */
    public static Optional<Summary> at(ServerLevel level, BlockPos pos) {
        requireMainThread(level.getServer());
        NetworkManager m = NetworkManager.get(level);
        return m.networkAt(pos).map(n -> summary(m, n, RuntimeService.current(level.getServer())));
    }

    /** The running network with runtime id {@code id}. */
    public static Optional<Summary> find(MinecraftServer server, long id) {
        return locate(server, id).map(f -> summary(f.manager, f.network, RuntimeService.current(server)));
    }

    public static Optional<Details> details(MinecraftServer server, long id) {
        return locate(server, id).map(f -> {
            Summary s = summary(f.manager, f.network, RuntimeService.current(server));
            Map<NodeKind, Integer> blocks = new EnumMap<>(NodeKind.class);
            for (NodeKind kind : NodeKind.values()) {
                blocks.put(kind, f.network.topology().count(kind));
            }
            NetworkManager.Running r = f.running;
            int jobs = CraftingJobs.get(server).jobs(r.key).size();
            return new Details(s, blocks, r.machines.machineCount(), r.storage.mountedCount(),
                    r.terminals.sessionCount(), jobs, r.interfaces.busy());
        });
    }

    /**
     * Asks the network's thread for its storage totals; {@code done} runs on the main thread. False
     * if there is no such network; {@code failed} runs if it stops first.
     */
    public static boolean storage(MinecraftServer server, long id, Consumer<Storage> done, Runnable failed) {
        Optional<Found> f = locate(server, id);
        if (f.isEmpty()) {
            return false;
        }
        RuntimeService.get(server).transfer(f.get().running.host, NetworkAdmin::storageOf, done, failed);
        return true;
    }

    /** Network thread. */
    private static Storage storageOf(RackNetwork n) {
        long[] items = totals(n.items());
        long[] fluids = totals(n.fluids());
        long[] chemicals = totals(n.chemicals());
        int reservations = n.items().openReservationCount() + n.fluids().openReservationCount()
                + n.chemicals().openReservationCount();
        return new Storage((int) items[0], (int) items[1], items[2], (int) fluids[0], (int) fluids[1], fluids[2],
                (int) chemicals[0], (int) chemicals[1], chemicals[2], reservations);
    }

    /** {units, types, total} over every mounted unit. */
    private static <K> long[] totals(NetworkStorage<K> storage) {
        long units = 0;
        java.util.Set<K> types = new java.util.HashSet<>();
        long total = 0;
        for (StorageUnit<K> u : storage.units()) {
            units++;
            types.addAll(u.contents().keySet());
            total += u.isInfinite() ? 0 : u.storedTotal(); // an endless supply is not stored
        }
        return new long[] {units, types.size(), total};
    }

    /** Stops the network and lets the next rebuild start it again from saved state. */
    public static boolean restart(MinecraftServer server, long id) {
        Optional<Found> f = locate(server, id);
        f.ifPresent(found -> found.manager.restartNetwork(found.running.controller));
        return f.isPresent();
    }

    /** The level and Controller of a running network (for teleporting). */
    public static Optional<ServerLevel> level(MinecraftServer server, long id) {
        return locate(server, id).map(f -> f.manager.level());
    }

    /** Its crafting jobs, as a Terminal lists them. Empty if there is no such network. */
    public static Optional<List<Job>> jobs(MinecraftServer server, long id) {
        return locate(server, id).map(f -> f.running.crafting.views(CraftingJobs.get(server).jobs(f.running.key)).stream()
                .map(j -> new Job(j.id(), j.target(), j.amount(), j.done(), j.total(),
                        j.status().name().toLowerCase(java.util.Locale.ROOT), j.requester()))
                .toList());
    }

    /** Cancels a job as a Terminal's Cancel does. Empty if there is no such network; false if no such job. */
    public static Optional<Boolean> cancelJob(MinecraftServer server, long id, long jobId) {
        return locate(server, id).map(f -> f.running.crafting.cancel(f.manager.level(), jobId));
    }

    // ---- internals --------------------------------------------------------------------------------

    private record Found(NetworkManager manager, NetworkIndex.Network<BlockPos> network, NetworkManager.Running running) {
    }

    private static Optional<Found> locate(MinecraftServer server, long id) {
        requireMainThread(server);
        if (id <= 0) {
            return Optional.empty();
        }
        for (NetworkManager m : NetworkManager.all()) {
            for (NetworkManager.Running r : m.running()) {
                if (r.host.id() == id) {
                    return m.networkAt(r.controller).map(n -> new Found(m, n, r));
                }
            }
        }
        return Optional.empty();
    }

    private static Summary summary(NetworkManager m, NetworkIndex.Network<BlockPos> n, RuntimeService service) {
        Topology<BlockPos> t = n.topology();
        BlockPos origin = t.nodes().iterator().next();
        BlockPos controller = t.controllers().size() == 1 ? t.controllers().get(0) : null;
        NetworkManager.Running r = t.status() == Topology.Status.ONLINE && controller != null
                ? m.runningAt(controller, true) : null;
        PortBudget.Allocation<BlockPos> ports = m.ports(n);
        ResourceKey<Level> dim = m.level().dimension();
        if (r == null || service == null) {
            return new Summary(dim, 0, controller, origin, t.status(), t.size(), t.count(NodeKind.RACK), ports.used(),
                    ports.capacity(), ports.disabled().size(), 0, false, 0, 0, 0, 0, TickStats.NONE, "");
        }
        PowerSnapshot<BlockPos> p = r.link.snapshot();
        return new Summary(dim, r.host.id(), controller, origin, t.status(), t.size(), t.count(NodeKind.RACK),
                ports.used(), ports.capacity(), ports.disabled().size(), p.draw(), p.online(), p.stored(), p.capacity(),
                r.mainTimes.mean(), r.mainTimes.peak(), service.stats(r.host), r.host.threadName());
    }

    private static void requireMainThread(MinecraftServer server) {
        if (!server.isSameThread()) {
            throw new IllegalStateException("NetworkAdmin may only be used on the server thread");
        }
    }
}
