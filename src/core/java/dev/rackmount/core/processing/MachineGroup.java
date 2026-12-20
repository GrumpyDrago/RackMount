package dev.rackmount.core.processing;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * A group of Machine Racks (DESIGN.md §7.5). Immutable; edited by making a new one.
 *
 * <ul>
 * <li><b>Parallel:</b> members share one server type and share their input and output slots.</li>
 * <li><b>Chain:</b> a directed acyclic graph. A member's outputs go to the members its edges lead
 * to (an edge may be limited to one item), round-robin among those that accept them; what no edge
 * takes stays in the member's own outputs.</li>
 * </ul>
 *
 * @param <P> rack id (position)
 * @param <F> edge filter (item key)
 */
public record MachineGroup<P, F>(int id, String name, int color, Mode mode, List<P> members, List<Edge<P, F>> edges) {

    public enum Mode {
        PARALLEL,
        CHAIN
    }

    /** Outputs of {@code from} may go to {@code to}; only {@code filter} if it is set. */
    public record Edge<P, F>(P from, P to, Optional<F> filter) {
        public Edge {
            Objects.requireNonNull(from, "from");
            Objects.requireNonNull(to, "to");
            filter = Objects.requireNonNullElse(filter, Optional.empty());
        }

        public boolean accepts(F key) {
            return filter.isEmpty() || filter.get().equals(key);
        }
    }

    /** Why a group cannot be saved as it is. */
    public enum Problem {
        TOO_LARGE,
        MIXED_TYPES,
        CYCLE,
        EDGE_OUTSIDE_GROUP,
        SELF_EDGE,
        DUPLICATE_MEMBER
    }

    public MachineGroup {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(mode, "mode");
        members = List.copyOf(members);
        edges = List.copyOf(edges);
    }

    public static <P, F> MachineGroup<P, F> of(int id, String name, int color, Mode mode) {
        return new MachineGroup<>(id, name, color, mode, List.of(), List.of());
    }

    public boolean contains(P rack) {
        return members.contains(rack);
    }

    public MachineGroup<P, F> withName(String name) {
        return new MachineGroup<>(id, name, color, mode, members, edges);
    }

    public MachineGroup<P, F> withColor(int color) {
        return new MachineGroup<>(id, name, color, mode, members, edges);
    }

    /** Edges are kept, but only a Chain uses them. */
    public MachineGroup<P, F> withMode(Mode mode) {
        return new MachineGroup<>(id, name, color, mode, members, edges);
    }

    public MachineGroup<P, F> withMember(P rack) {
        if (members.contains(rack)) {
            return this;
        }
        List<P> m = new ArrayList<>(members);
        m.add(rack);
        return new MachineGroup<>(id, name, color, mode, m, edges);
    }

    /** Removes the member and every edge touching it. */
    public MachineGroup<P, F> withoutMember(P rack) {
        List<P> m = new ArrayList<>(members);
        m.remove(rack);
        List<Edge<P, F>> e = new ArrayList<>();
        for (Edge<P, F> edge : edges) {
            if (!edge.from().equals(rack) && !edge.to().equals(rack)) {
                e.add(edge);
            }
        }
        return new MachineGroup<>(id, name, color, mode, m, e);
    }

    /** Adds (or replaces) the edge from {@code from} to {@code to}; both become members. */
    public MachineGroup<P, F> withEdge(P from, P to, Optional<F> filter) {
        MachineGroup<P, F> g = withMember(from).withMember(to).withoutEdge(from, to);
        List<Edge<P, F>> e = new ArrayList<>(g.edges);
        e.add(new Edge<>(from, to, filter));
        return new MachineGroup<>(id, name, color, mode, g.members, e);
    }

    public MachineGroup<P, F> withoutEdge(P from, P to) {
        List<Edge<P, F>> e = new ArrayList<>();
        for (Edge<P, F> edge : edges) {
            if (!(edge.from().equals(from) && edge.to().equals(to))) {
                e.add(edge);
            }
        }
        return new MachineGroup<>(id, name, color, mode, members, e);
    }

    /** Edges leaving {@code rack}, in the order they were added. */
    public List<Edge<P, F>> edgesFrom(P rack) {
        List<Edge<P, F>> out = new ArrayList<>();
        for (Edge<P, F> e : edges) {
            if (e.from().equals(rack)) {
                out.add(e);
            }
        }
        return out;
    }

    /**
     * What is wrong with this group, empty if nothing.
     *
     * @param typeOf  server type of a member (any value with equals; null if unknown)
     * @param maxSize largest allowed group (DESIGN.md §11)
     */
    public Set<Problem> problems(Function<P, ?> typeOf, int maxSize) {
        Set<Problem> problems = new LinkedHashSet<>();
        if (members.size() > maxSize) {
            problems.add(Problem.TOO_LARGE);
        }
        if (new HashSet<>(members).size() != members.size()) {
            problems.add(Problem.DUPLICATE_MEMBER);
        }
        if (mode == Mode.PARALLEL) {
            Set<Object> types = new HashSet<>();
            for (P m : members) {
                types.add(typeOf.apply(m));
            }
            if (types.size() > 1) {
                problems.add(Problem.MIXED_TYPES);
            }
        } else {
            for (Edge<P, F> e : edges) {
                if (!members.contains(e.from()) || !members.contains(e.to())) {
                    problems.add(Problem.EDGE_OUTSIDE_GROUP);
                }
                if (e.from().equals(e.to())) {
                    problems.add(Problem.SELF_EDGE);
                }
            }
            if (hasCycle()) {
                problems.add(Problem.CYCLE);
            }
        }
        return problems;
    }

    /** Whether the edges form a cycle (iterative depth-first search). */
    public boolean hasCycle() {
        Map<P, List<P>> next = new HashMap<>();
        for (Edge<P, F> e : edges) {
            next.computeIfAbsent(e.from(), k -> new ArrayList<>()).add(e.to());
        }
        Map<P, Integer> state = new HashMap<>(); // 1 = on the current path, 2 = done
        for (P start : next.keySet()) {
            if (state.containsKey(start)) {
                continue;
            }
            List<P> stack = new ArrayList<>();
            List<Integer> index = new ArrayList<>();
            stack.add(start);
            index.add(0);
            state.put(start, 1);
            while (!stack.isEmpty()) {
                int top = stack.size() - 1;
                P node = stack.get(top);
                List<P> outs = next.getOrDefault(node, List.of());
                int i = index.get(top);
                if (i < outs.size()) {
                    index.set(top, i + 1);
                    P to = outs.get(i);
                    Integer s = state.get(to);
                    if (s == null) {
                        state.put(to, 1);
                        stack.add(to);
                        index.add(0);
                    } else if (s == 1) {
                        return true;
                    }
                } else {
                    state.put(node, 2);
                    stack.remove(top);
                    index.remove(top);
                }
            }
        }
        return false;
    }
}
