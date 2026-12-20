package dev.rackmount.world;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

/** Identifies a network across restarts: its Controller's dimension and position. */
public record NetworkKey(ResourceKey<Level> dimension, BlockPos controller) {
    public NetworkKey {
        controller = controller.immutable();
    }
}