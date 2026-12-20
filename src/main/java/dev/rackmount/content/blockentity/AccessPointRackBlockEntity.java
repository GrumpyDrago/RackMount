package dev.rackmount.content.blockentity;

import dev.rackmount.config.RackmountConfig;
import dev.rackmount.content.RackmountBlockEntities;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;

/** Gives Wireless Terminals of its network a range ({@code accessPointRange}) around it (DESIGN.md §3.1). */
public final class AccessPointRackBlockEntity extends RackBlockEntity {

    public AccessPointRackBlockEntity(BlockPos pos, BlockState state) {
        super(RackmountBlockEntities.ACCESS_POINT_RACK.get(), pos, state, false);
    }

    @Override
    public long draw() {
        return RackmountConfig.ACCESS_POINT_IDLE.get();
    }

    @Override
    public int ports() {
        return RackmountConfig.ACCESS_POINT_PORTS.get();
    }
}
