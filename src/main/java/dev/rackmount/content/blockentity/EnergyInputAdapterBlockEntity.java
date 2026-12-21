package dev.rackmount.content.blockentity;

import dev.rackmount.config.RackmountConfig;
import dev.rackmount.content.RackmountBlockEntities;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;

/**
 * An Energy Input Adapter (DESIGN.md §6.2). Holds no energy: what it takes goes straight to the
 * network's pool. Counts what it took this tick for its {@code energyInputAdapterMaxInput} limit
 * (not saved; a new tick starts at zero). Main thread only; never ticks.
 */
public final class EnergyInputAdapterBlockEntity extends RackBlockEntity {

    private long tick = Long.MIN_VALUE;
    private long takenThisTick;

    public EnergyInputAdapterBlockEntity(BlockPos pos, BlockState state) {
        super(RackmountBlockEntities.ENERGY_INPUT_ADAPTER.get(), pos, state, false);
    }

    /** What it may still take in game tick {@code now}. */
    public long room(long now) {
        long max = RackmountConfig.ENERGY_INPUT_ADAPTER_MAX_INPUT.get();
        return now == tick ? Math.max(0, max - takenThisTick) : max;
    }

    /** Records {@code amount} taken in game tick {@code now}. */
    public void took(long now, long amount) {
        if (now != tick) {
            tick = now;
            takenThisTick = 0;
        }
        takenThisTick += amount;
    }

    @Override
    public long draw() {
        return RackmountConfig.ENERGY_INPUT_ADAPTER_IDLE.get();
    }

    @Override
    public int ports() {
        return RackmountConfig.ENERGY_INPUT_ADAPTER_PORTS.get();
    }
}
