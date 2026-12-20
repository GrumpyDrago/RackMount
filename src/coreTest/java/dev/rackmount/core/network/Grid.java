package dev.rackmount.core.network;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** An in-memory block grid standing in for the world in core tests. */
final class Grid implements GraphView<Grid.Pos> {

    record Pos(int x, int y, int z) {
        List<Pos> neighbors() {
            return List.of(new Pos(x + 1, y, z), new Pos(x - 1, y, z), new Pos(x, y + 1, z),
                    new Pos(x, y - 1, z), new Pos(x, y, z + 1), new Pos(x, y, z - 1));
        }
    }

    static Pos p(int x) {
        return new Pos(x, 0, 0);
    }

    static Pos p(int x, int y, int z) {
        return new Pos(x, y, z);
    }

    private final Map<Pos, Node> nodes = new HashMap<>();

    Grid put(Pos pos, NodeKind kind) {
        return put(pos, kind, NodeColor.NONE);
    }

    Grid put(Pos pos, NodeKind kind, NodeColor color) {
        nodes.put(pos, new Node(kind, color));
        return this;
    }

    /** Cables along x from {@code from} to {@code to} inclusive. */
    Grid cables(int from, int to, NodeColor color) {
        for (int x = from; x <= to; x++) {
            put(p(x), NodeKind.CABLE, color);
        }
        return this;
    }

    Grid remove(Pos pos) {
        nodes.remove(pos);
        return this;
    }

    @Override
    public Node node(Pos pos) {
        return nodes.get(pos);
    }

    @Override
    public Iterable<Pos> neighbors(Pos pos) {
        return pos.neighbors();
    }
}
