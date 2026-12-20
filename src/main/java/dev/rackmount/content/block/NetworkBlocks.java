package dev.rackmount.content.block;

import dev.rackmount.world.NetworkManager;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

/** Rebuild triggers shared by all network blocks (DESIGN.md §4). */
final class NetworkBlocks {

    private NetworkBlocks() {
    }

    /** Called from onPlace. A state change of the same block (e.g. status) is not a topology change. */
    static void placed(BlockState state, Level level, BlockPos pos, BlockState oldState) {
        if (!oldState.is(state.getBlock()) && level instanceof ServerLevel serverLevel) {
            NetworkManager.get(serverLevel).markDirty(pos);
        }
    }

    /** Called from onRemove. Replacing with another network block (recolor) also counts. */
    static void removed(BlockState state, Level level, BlockPos pos, BlockState newState) {
        if (!state.is(newState.getBlock()) && level instanceof ServerLevel serverLevel) {
            NetworkManager.get(serverLevel).markDirty(pos);
            if (!(newState.getBlock() instanceof NetworkBlock)) {
                dev.rackmount.world.Placers.get(serverLevel).remove(pos); // a recolored cable keeps its placer
            }
        }
    }
}
