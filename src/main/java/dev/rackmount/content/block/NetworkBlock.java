package dev.rackmount.content.block;

import dev.rackmount.core.network.NodeColor;
import dev.rackmount.core.network.NodeKind;
import net.minecraft.world.level.block.state.BlockState;

/** A block that is part of a Rackmount network (DESIGN.md §3.1). */
public interface NetworkBlock {

    NodeKind nodeKind();

    /** Uncolored unless this is a colored cable. */
    default NodeColor nodeColor(BlockState state) {
        return NodeColor.NONE;
    }
}
