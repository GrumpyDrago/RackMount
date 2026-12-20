package dev.rackmount.core.network;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Which network every known network block belongs to, and the batch rebuild (DESIGN.md §4).
 *
 * <p>A rebuild takes the batch of changed positions, finds every network they touch (the changed
 * blocks and their neighbours), drops those networks, and flood-fills again from the same places,
 * once per connected component. Placing 20 connected cables in one batch is one flood fill.
 *
 * <p>Not thread-safe: used only on the thread that may read the world (the main thread).
 *
 * @param <P> position type
 */
public final class NetworkIndex<P> {

    /** A network: an id that stays stable for its lifetime, plus its topology. */
    public record Network<P>(long id, Topology<P> topology) {
    }

    /** What a rebuild changed. */
    public record Result<P>(List<Network<P>> removed, List<Network<P>> added, int floodFills) {
    }

    private final Map<P, Network<P>> byPos = new HashMap<>();
    private final Map<Long, Network<P>> networks = new LinkedHashMap<>();
    private long nextId = 1;

    public Network<P> networkAt(P pos) {
        return byPos.get(pos);
    }

    public Collection<Network<P>> networks() {
        return List.copyOf(networks.values());
    }

    public Result<P> rebuild(Set<P> changed, GraphView<P> view, int maxNodes) {
        // Seeds: every changed position and its neighbours.
        Set<P> seeds = new LinkedHashSet<>();
        for (P pos : changed) {
            seeds.add(pos);
            for (P n : view.neighbors(pos)) {
                seeds.add(n);
            }
        }

        // Drop every network a seed belongs to; their blocks are re-seeded so split-off parts are found.
        List<Network<P>> removed = new ArrayList<>();
        Set<Long> removedIds = new HashSet<>();
        for (P seed : seeds) {
            Network<P> old = byPos.get(seed);
            if (old != null && removedIds.add(old.id())) {
                removed.add(old);
            }
        }
        Deque<P> work = new ArrayDeque<>(seeds);
        for (Network<P> old : removed) {
            networks.remove(old.id());
            for (P pos : old.topology().nodes()) {
                byPos.remove(pos);
                work.add(pos);
            }
        }

        // One flood fill per component not yet covered.
        Set<P> covered = new HashSet<>();
        Set<P> oversized = new HashSet<>();
        List<Network<P>> added = new ArrayList<>();
        int fills = 0;
        while (!work.isEmpty()) {
            P pos = work.poll();
            if (covered.contains(pos) || byPos.containsKey(pos) || view.node(pos) == null) {
                continue;
            }
            Topology<P> topology = Topology.discover(pos, view, maxNodes, oversized::contains);
            fills++;
            covered.addAll(topology.nodes());
            if (topology.status() == Topology.Status.TOO_LARGE) {
                oversized.addAll(topology.nodes());
            }
            Network<P> network = new Network<>(nextId++, topology);
            networks.put(network.id(), network);
            for (P node : topology.nodes()) {
                byPos.put(node, network);
            }
            added.add(network);
        }
        return new Result<>(List.copyOf(removed), List.copyOf(added), fills);
    }

    /** Forgets everything (level unloaded). */
    public void clear() {
        byPos.clear();
        networks.clear();
    }
}
