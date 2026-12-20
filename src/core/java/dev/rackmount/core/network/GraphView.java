package dev.rackmount.core.network;

/**
 * Read access to the blocks a flood fill walks over. The mod implements this over the world on the
 * main thread (DESIGN.md §4); tests implement it over a map.
 *
 * @param <P> position type
 */
public interface GraphView<P> {

    /** Description of a network block. */
    record Node(NodeKind kind, NodeColor color) {
    }

    /** The network block at {@code pos}, or null if there is none or it is not loaded. */
    Node node(P pos);

    /** Positions directly adjacent to {@code pos} (they need not be network blocks). */
    Iterable<P> neighbors(P pos);
}
