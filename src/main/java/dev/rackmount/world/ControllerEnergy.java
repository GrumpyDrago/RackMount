package dev.rackmount.world;

import dev.rackmount.core.power.PowerSnapshot;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.energy.IEnergyStorage;

/**
 * The Controller's energy capability: one of the network's inputs, with Energy Input Adapters ({@link AdapterEnergy}, DESIGN.md §6.2). Receive only.
 * Main thread only (CLAUDE.md rule 1); off the main thread it accepts nothing.
 *
 * <p>Holds no energy itself and looks the network up on every call, so a cached instance stays
 * correct when the network restarts or the Controller goes away.
 */
public final class ControllerEnergy implements IEnergyStorage {

    private final ServerLevel level;
    private final BlockPos pos;

    private ControllerEnergy(ServerLevel level, BlockPos pos) {
        this.level = level;
        this.pos = pos;
    }

    /** Capability provider: null on the client. */
    public static IEnergyStorage of(Level level, BlockPos pos) {
        return level instanceof ServerLevel serverLevel ? new ControllerEnergy(serverLevel, pos.immutable()) : null;
    }

    private boolean onMainThread() {
        return level.getServer().isSameThread();
    }

    @Override
    public int receiveEnergy(int toReceive, boolean simulate) {
        if (!onMainThread()) {
            return 0;
        }
        return NetworkManager.get(level).acceptEnergy(pos, toReceive, simulate);
    }

    @Override
    public int extractEnergy(int toExtract, boolean simulate) {
        return 0;
    }

    @Override
    public int getEnergyStored() {
        PowerSnapshot<BlockPos> s = snapshot();
        return s == null ? 0 : (int) Math.min(Integer.MAX_VALUE, s.stored());
    }

    @Override
    public int getMaxEnergyStored() {
        PowerSnapshot<BlockPos> s = snapshot();
        return s == null ? 0 : (int) Math.min(Integer.MAX_VALUE, s.capacity());
    }

    @Override
    public boolean canExtract() {
        return false;
    }

    @Override
    public boolean canReceive() {
        return true;
    }

    private PowerSnapshot<BlockPos> snapshot() {
        return onMainThread() ? NetworkManager.get(level).power(pos).orElse(null) : null;
    }
}