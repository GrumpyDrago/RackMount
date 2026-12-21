package dev.rackmount.world;

import dev.rackmount.content.block.NetworkBlock;
import dev.rackmount.core.network.GraphView;
import dev.rackmount.core.network.NodeColor;
import dev.rackmount.core.network.NodeKind;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;

/**
 * The world as the flood fill sees it. Main thread only (CLAUDE.md rule 1). Blocks in unloaded
 * chunks count as absent (DESIGN.md §4); the fill never loads chunks.
 */
final class WorldGraphView implements GraphView<BlockPos> {

    private static final Map<NodeKind, Map<NodeColor, Node>> NODES = new EnumMap<>(NodeKind.class);

    static {
        for (NodeKind kind : NodeKind.values()) {
            Map<NodeColor, Node> byColor = new EnumMap<>(NodeColor.class);
            for (NodeColor color : NodeColor.values()) {
                byColor.put(color, new Node(kind, color));
            }
            NODES.put(kind, byColor);
        }
    }

    private final ServerLevel level;

    WorldGraphView(ServerLevel level) {
        this.level = level;
    }

    @Override
    public Node node(BlockPos pos) {
        if (!level.isLoaded(pos)) {
            return null;
        }
        BlockState state = level.getBlockState(pos);
        if (state.getBlock() instanceof NetworkBlock block) {
            return NODES.get(block.nodeKind(state)).get(block.nodeColor(state));
        }
        return null;
    }

    @Override
    public Iterable<BlockPos> neighbors(BlockPos pos) {
        List<BlockPos> list = new ArrayList<>(6);
        for (Direction d : Direction.values()) {
            list.add(pos.relative(d));
        }
        return list;
    }
}
