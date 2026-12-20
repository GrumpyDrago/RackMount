package dev.rackmount.core.network;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * One connected component of network blocks, found by a bounded flood fill (DESIGN.md Â§4).
 * Immutable, so it can be handed to other threads.
 *
 * @param <P> position type
 */
public final class Topology<P> {

    public enum Status {
        /** Exactly one controller: the network works. */
        ONLINE,
        /** No controller: blocks are inert. */
        NO_CONTROLLER,
        /** Two or more controllers: nothing operates until resolved. */
        CONFLICT,
        /** More blocks than {@code maxNetworkBlocks}: treated as not working. */
        TOO_LARGE
    }

    private final Set<P> nodes;
    private final List<P> controllers;
    private final Map<NodeKind, Integer> counts;
    /** Positions of every block except cables, by kind. */
    private final Map<NodeKind, List<P>> positions;
    private final Status status;

    private Topology(Set<P> nodes, List<P> controllers, Map<NodeKind, Integer> counts,
                     Map<NodeKind, List<P>> positions, Status status) {
        this.nodes = nodes;
        this.controllers = controllers;
        this.counts = counts;
        this.positions = positions;
        this.status = status;
    }

    /**
     * Flood-fills from {@code start}. Two adjacent network blocks are connected when their colors
     * connect ({@link NodeColor#connectsTo}). Stops after {@code maxNodes} blocks and reports
     * {@link Status#TOO_LARGE}; the nodes found so far are still returned.
     *
     * @return the component containing {@code start}, or null if {@code start} is not a network block
     */
    public static <P> Topology<P> discover(P start, GraphView<P> view, int maxNodes) {
        return discover(start, view, maxNodes, pos -> false);
    }

    /**
     * Like {@link #discover(Object, GraphView, int)}, but if the fill reaches a connected block for
     * which {@code oversized} is true (it belongs to a component already found to be too large),
     * that block is not entered and the result is {@link Status#TOO_LARGE}. This keeps the remainder
     * of an oversized component from looking like a small working network.
     */
    public static <P> Topology<P> discover(P start, GraphView<P> view, int maxNodes,
                                           java.util.function.Predicate<P> oversized) {
        Objects.requireNonNull(start, "start");
        if (maxNodes < 1) {
            throw new IllegalArgumentException("maxNodes must be >= 1: " + maxNodes);
        }
        GraphView.Node first = view.node(start);
        if (first == null) {
            return null;
        }
        Set<P> visited = new LinkedHashSet<>();
        List<P> controllers = new ArrayList<>();
        Map<NodeKind, Integer> counts = new EnumMap<>(NodeKind.class);
        Map<NodeKind, List<P>> positions = new EnumMap<>(NodeKind.class);
        Deque<P> queue = new ArrayDeque<>();
        Map<P, GraphView.Node> known = new HashMap<>();
        visited.add(start);
        known.put(start, first);
        queue.add(start);
        boolean tooLarge = false;

        while (!queue.isEmpty()) {
            P pos = queue.poll();
            GraphView.Node node = known.get(pos);
            counts.merge(node.kind(), 1, Integer::sum);
            if (node.kind() != NodeKind.CABLE) {
                positions.computeIfAbsent(node.kind(), k -> new ArrayList<>()).add(pos);
            }
            if (node.kind() == NodeKind.CONTROLLER) {
                controllers.add(pos);
            }
            for (P next : view.neighbors(pos)) {
                if (visited.contains(next)) {
                    continue;
                }
                GraphView.Node other = view.node(next);
                if (other == null || !node.color().connectsTo(other.color())) {
                    continue;
                }
                if (oversized.test(next)) {
                    tooLarge = true;
                    continue;
                }
                if (visited.size() >= maxNodes) {
                    tooLarge = true;
                    break;
                }
                visited.add(next);
                known.put(next, other);
                queue.add(next);
            }
            if (tooLarge) {
                // Count what was already queued, then stop.
                while (!queue.isEmpty()) {
                    P rest = queue.poll();
                    GraphView.Node n = known.get(rest);
                    counts.merge(n.kind(), 1, Integer::sum);
                    if (n.kind() != NodeKind.CABLE) {
                        positions.computeIfAbsent(n.kind(), k -> new ArrayList<>()).add(rest);
                    }
                    if (n.kind() == NodeKind.CONTROLLER) {
                        controllers.add(rest);
                    }
                }
            }
        }

        Status status;
        if (tooLarge) {
            status = Status.TOO_LARGE;
        } else if (controllers.isEmpty()) {
            status = Status.NO_CONTROLLER;
        } else if (controllers.size() > 1) {
            status = Status.CONFLICT;
        } else {
            status = Status.ONLINE;
        }
        Map<NodeKind, List<P>> frozen = new EnumMap<>(NodeKind.class);
        positions.forEach((k, v) -> frozen.put(k, List.copyOf(v)));
        return new Topology<>(Set.copyOf(visited), List.copyOf(controllers), Map.copyOf(counts), frozen, status);
    }

    public Set<P> nodes() {
        return nodes;
    }

    public int size() {
        return nodes.size();
    }

    public List<P> controllers() {
        return controllers;
    }

    public int count(NodeKind kind) {
        return counts.getOrDefault(kind, 0);
    }

    /** Positions of the blocks of {@code kind}, in discovery order. Empty for {@link NodeKind#CABLE}. */
    public List<P> positions(NodeKind kind) {
        return positions.getOrDefault(kind, List.of());
    }

    public Status status() {
        return status;
    }

    public boolean contains(P pos) {
        return nodes.contains(pos);
    }

    @Override
    public String toString() {
        return "Topology[" + status + ", " + nodes.size() + " blocks, " + controllers.size() + " controllers]";
    }
}
