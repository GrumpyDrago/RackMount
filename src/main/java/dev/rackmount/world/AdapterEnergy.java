package dev.rackmount.world;

import dev.rackmount.content.blockentity.EnergyInputAdapterBlockEntity;
import dev.rackmount.core.power.PowerSnapshot;
import net.minecraft.server.level.ServerLevel;
import net.neoforged.neoforge.energy.IEnergyStorage;

/**
 * An Energy Input Adapter's energy capability (DESIGN.md §6.2): receive only, into the pool of the
 * network it is part of, as the Controller's ({@link ControllerEnergy}), and at most
 * {@code energyInputAdapterMaxInput} per tick. Main thread only (CLAUDE.md rule 1); off the main
 * thread it accepts nothing. Looks the network up on every call, so a cached instance stays correct.
 */
public final class AdapterEnergy implements IEnergyStorage {

    private final ServerLevel level;
    private final EnergyInputAdapterBlockEntity adapter;

    private AdapterEnergy(ServerLevel level, EnergyInputAdapterBlockEntity adapter) {
        this.level = level;
        this.adapter = adapter;
    }

    /** Capability provider: null on the client. */
    public static IEnergyStorage of(EnergyInputAdapterBlockEntity adapter) {
        return adapter.getLevel() instanceof ServerLevel serverLevel ? new AdapterEnergy(serverLevel, adapter) : null;
    }

    private boolean usable() {
        return level.getServer().isSameThread() && !adapter.isRemoved();
    }

    @Override
    public int receiveEnergy(int toReceive, boolean simulate) {
        if (!usable() || toReceive <= 0) {
            return 0;
        }
        long now = level.getGameTime();
        int max = (int) Math.min(toReceive, adapter.room(now));
        int accepted = NetworkManager.get(level).acceptEnergyAt(adapter.getBlockPos(), max, simulate);
        if (!simulate && accepted > 0) {
            adapter.took(now, accepted);
        }
        return accepted;
    }

    @Override
    public int extractEnergy(int toExtract, boolean simulate) {
        return 0;
    }

    @Override
    public int getEnergyStored() {
        PowerSnapshot<net.minecraft.core.BlockPos> s = snapshot();
        return s == null ? 0 : (int) Math.min(Integer.MAX_VALUE, s.stored());
    }

    @Override
    public int getMaxEnergyStored() {
        PowerSnapshot<net.minecraft.core.BlockPos> s = snapshot();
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

    private PowerSnapshot<net.minecraft.core.BlockPos> snapshot() {
        return usable() ? NetworkManager.get(level).powerAt(adapter.getBlockPos()).orElse(null) : null;
    }
}
