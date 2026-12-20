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
 * <p><b>Access</b> (DESIGN.md §10, BUILD): a rebuild first finds each whole connected component,
 * then asks {@link Access} which of its blocks may not join. Those blocks are left out (as if they
 * were not there) and the rest is filled again; it may fall apart into several networks. A
 * component is always judged as a whole, so a later rebuild of any part of it judges it again.
 *
 * <p>Not thread-safe: used only on the thread that may read the world (the main thread).
 *
 * @param <P> position type
 */
public final class NetworkIndex<P> {

    /** A network: an id that stays stable for its lifetime, plus its topology. */
    public record Network<P>(long id, Topology<P> topology) {
    }

    /** What a rebuild changed. {@code excluded}: blocks left out by {@link Access} in this rebuild. */
    public record Result<P>(List<Network<P>> removed, List<Network<P>> added, int floodFills, Set<P> excluded) {
        public Result(List<Network<P>> removed, List<Network<P>> added, int floodFills) {
            this(removed, added, floodFills, Set.of());
        }
    }

    /** Decides which blocks of a whole connected component may not join a network. */
    @FunctionalInterface
    public interface Access<P> {
        /** @return blocks of {@code component} to leave out (empty: all join) */
        Set<P> excluded(Topology<P> component);

        static <P> Access<P> all() {
            return component -> Set.of();
        }
    }

    private final Map<P, Network<P>> byPos = new HashMap<>();
    private final Map<Long, Network<P>> networks = new LinkedHashMap<>();
    private final Set<P> excluded = new HashSet<>();
    private long nextId = 1;

    public Network<P> networkAt(P pos) {
        return byPos.get(pos);
    }

    /** Whether {@code pos} was left out of its network by {@link Access} in the last rebuild that reached it. */
    public boolean isExcluded(P pos) {
        return excluded.contains(pos);
    }

    public Collection<Network<P>> networks() {
        return List.copyOf(networks.values());
    }

    public Result<P> rebuild(Set<P> changed, GraphView<P> view, int maxNodes) {
        return rebuild(changed, view, maxNodes, Access.all());
    }

    public Result<P> rebuild(Set<P> changed, GraphView<P> view, int maxNodes, Access<P> access) {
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
        excluded.removeAll(seeds);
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
        Set<P> newlyExcluded = new HashSet<>();
        int fills = 0;
        while (!work.isEmpty()) {
            P pos = work.poll();
            if (covered.contains(pos) || byPos.containsKey(pos) || view.node(pos) == null) {
                continue;
            }
            Topology<P> whole = Topology.discover(pos, view, maxNodes, oversized::contains);
            fills++;
            covered.addAll(whole.nodes());
            // Parts of this component that earlier exclusions split off are judged again with it.
            for (P node : whole.nodes()) {
                Network<P> old = byPos.get(node);
                if (old != null && removedIds.add(old.id())) {
                    removed.add(old);
                    networks.remove(old.id());
                    for (P p : old.topology().nodes()) {
                        byPos.remove(p);
                    }
                }
            }
            excluded.removeAll(whole.nodes());
            if (whole.status() == Topology.Status.TOO_LARGE) {
                oversized.addAll(whole.nodes());
                add(whole, added);
                continue;
            }
            Set<P> out = new HashSet<>(access.excluded(whole));
            out.retainAll(whole.nodes());
            if (out.isEmpty()) {
                add(whole, added);
                continue;
            }
            excluded.addAll(out);
            newlyExcluded.addAll(out);
            GraphView<P> without = new GraphView<>() {
                @Override
                public Node node(P p) {
                    return out.contains(p) ? null : view.node(p);
                }

                @Override
                public Iterable<P> neighbors(P p) {
                    return view.neighbors(p);
                }
            };
            Set<P> placed = new HashSet<>();
            for (P node : whole.nodes()) {
                if (!out.contains(node) && !placed.contains(node)) {
                    Topology<P> piece = Topology.discover(node, without, maxNodes);
                    fills++;
                    placed.addAll(piece.nodes());
                    add(piece, added);
                }
            }
        }
        return new Result<>(List.copyOf(removed), List.copyOf(added), fills, Set.copyOf(newlyExcluded));
    }

    private void add(Topology<P> topology, List<Network<P>> added) {
        Network<P> network = new Network<>(nextId++, topology);
        networks.put(network.id(), network);
        for (P node : topology.nodes()) {
            byPos.put(node, network);
        }
        added.add(network);
    }

    /** Forgets everything (level unloaded). */
    public void clear() {
        excluded.clear();
        byPos.clear();
        networks.clear();
    }
}
