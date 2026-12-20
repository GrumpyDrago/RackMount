package dev.rackmount.content.blockentity;

import dev.rackmount.config.RackmountConfig;
import dev.rackmount.content.RackmountBlockEntities;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;

/** A Terminal (DESIGN.md §3.1): player access to the network's storage. Critical by default (§6.4). */
public final class TerminalBlockEntity extends RackBlockEntity {

    public TerminalBlockEntity(BlockPos pos, BlockState state) {
        super(RackmountBlockEntities.TERMINAL.get(), pos, state, true);
    }

    @Override
    public long draw() {
        return RackmountConfig.TERMINAL_IDLE.get();
    }

    @Override
    public int ports() {
        return RackmountConfig.TERMINAL_PORTS.get();
    }
}
