package dev.rackmount.content.blockentity;

import dev.rackmount.config.RackmountConfig;
import dev.rackmount.content.RackmountBlockEntities;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;

/** Settings of a Load Bank Rack: a creative test load with a fixed draw from config. */
public final class LoadBankRackBlockEntity extends RackBlockEntity {

    public LoadBankRackBlockEntity(BlockPos pos, BlockState state) {
        super(RackmountBlockEntities.LOAD_BANK_RACK.get(), pos, state, false);
    }

    @Override
    public long draw() {
        return RackmountConfig.LOAD_BANK_DRAW.get();
    }

    @Override
    public int ports() {
        return RackmountConfig.LOAD_BANK_PORTS.get();
    }
}