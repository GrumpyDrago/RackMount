package dev.rackmount.world;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;

/**
 * World lookups for per-tick network code that never load a chunk or keep one loaded (DESIGN.md §4:
 * a rack in an unloaded chunk is absent). {@code level.getBlockEntity} and {@code getBlockState}
 * cannot be used there: on the main thread they add a one-tick load ticket to the chunk each time
 * (verified in 1.21.1 {@code ServerChunkCache.getChunkFutureMainThread}), so asking every tick
 * keeps the chunk loaded for good, and asking about an unloaded chunk loads it from disk.
 * Main thread only.
 */
final class LoadedBlocks {

    private LoadedBlocks() {
    }

    /** The chunk at {@code pos} if it is fully loaded, without adding a ticket; else null. */
    private static LevelChunk chunk(ServerLevel level, BlockPos pos) {
        if (!level.isLoaded(pos)) {
            return null;
        }
        return level.getChunkSource().getChunkNow(SectionPos.blockToSectionCoord(pos.getX()),
                SectionPos.blockToSectionCoord(pos.getZ()));
    }

    /** The block entity at {@code pos}, or null if there is none or its chunk is not loaded. */
    static BlockEntity blockEntity(ServerLevel level, BlockPos pos) {
        LevelChunk chunk = chunk(level, pos);
        return chunk == null ? null : chunk.getBlockEntity(pos, LevelChunk.EntityCreationType.IMMEDIATE);
    }

    /** The block state at {@code pos}, or void air if its chunk is not loaded. */
    static BlockState blockState(ServerLevel level, BlockPos pos) {
        LevelChunk chunk = chunk(level, pos);
        return chunk == null ? Blocks.VOID_AIR.defaultBlockState() : chunk.getBlockState(pos);
    }
}
