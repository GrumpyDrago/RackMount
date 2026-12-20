package dev.rackmount.content.blockentity;

import dev.rackmount.world.NetworkManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;

/**
 * A rack with power settings (DESIGN.md §6.4): priority 0-9 (default 5) and the Critical toggle.
 * Holds settings only; it never ticks (CLAUDE.md rule 4). Main thread only.
 */
public abstract class RackBlockEntity extends BlockEntity {

    public static final int MIN_PRIORITY = 0;
    public static final int MAX_PRIORITY = 9;
    public static final int DEFAULT_PRIORITY = 5;

    private int priority = DEFAULT_PRIORITY;
    private boolean critical;
    /** Game time this rack joined the world; later means "more recently added" (ties, §5/§6.4). */
    private long addedAt = -1;

    protected RackBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state, boolean criticalByDefault) {
        super(type, pos, state);
        this.critical = criticalByDefault;
    }

    /** Energy drawn per tick while running. */
    public abstract long draw();

    /** Ports used (DESIGN.md §3.1). */
    public abstract int ports();

    public int priority() {
        return priority;
    }

    public boolean critical() {
        return critical;
    }

    public long addedAt() {
        return Math.max(addedAt, 0);
    }

    public void setPriority(int priority) {
        this.priority = Math.clamp(priority, MIN_PRIORITY, MAX_PRIORITY);
        changed();
    }

    public void setCritical(boolean critical) {
        this.critical = critical;
        changed();
    }

    private void changed() {
        setChanged();
        if (level instanceof ServerLevel serverLevel) {
            NetworkManager.get(serverLevel).markPowerDirty(worldPosition);
        }
    }

    @Override
    public void setLevel(Level level) {
        super.setLevel(level);
        if (addedAt < 0 && !level.isClientSide) {
            addedAt = level.getGameTime(); // newly placed (a loaded rack already has it)
        }
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        tag.putInt("priority", priority);
        tag.putBoolean("critical", critical);
        tag.putLong("added_at", addedAt());
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        if (tag.contains("priority")) {
            priority = Math.clamp(tag.getInt("priority"), MIN_PRIORITY, MAX_PRIORITY);
        }
        if (tag.contains("critical")) {
            critical = tag.getBoolean("critical");
        }
        if (tag.contains("added_at")) {
            addedAt = tag.getLong("added_at");
        }
    }
}