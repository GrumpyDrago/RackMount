package dev.rackmount.content.blockentity;

import dev.rackmount.world.NetworkManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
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
    /** Server: the visual state last sent to clients. Client: the one received (Phase 23). */
    private byte[] visual = new byte[0];
    private String icon = "";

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

    // ---- what clients see on the rack's faces (Phase 23, DESIGN.md §3.3) --------------------------

    /**
     * The rack's visual state, one byte per bay (what is installed and its state): what the
     * renderer draws. Racks without bays have none. Main thread, server side.
     */
    protected byte[] visualState() {
        return new byte[0];
    }

    /** An item id the renderer draws in the rack's bay (a Machine Rack's machine), or "". */
    protected String visualIcon() {
        return "";
    }

    /**
     * Server: sends the visual state to clients if it changed. Called when what a bay shows may have
     * changed (a slot, a mount state, a machine's status); never per tick (CLAUDE.md rule 4).
     */
    protected final void syncVisual() {
        if (level == null || level.isClientSide || isRemoved()) {
            return;
        }
        byte[] now = visualState();
        String nowIcon = visualIcon();
        if (java.util.Arrays.equals(now, visual) && nowIcon.equals(icon)) {
            return;
        }
        visual = now;
        icon = nowIcon;
        BlockState state = getBlockState();
        level.sendBlockUpdated(worldPosition, state, state, Block.UPDATE_CLIENTS);
    }

    /** Client: the bays' state as last received; server: as last sent. */
    public byte[] shownVisual() {
        return visual;
    }

    public String shownIcon() {
        return icon;
    }

    /** Only the visual state goes to clients; contents and settings stay on the server. */
    @Override
    public CompoundTag getUpdateTag(HolderLookup.Provider registries) {
        CompoundTag tag = new CompoundTag();
        if (level != null && !level.isClientSide) {
            visual = visualState(); // a chunk sent to a player shows the rack as it is now
            icon = visualIcon();
        }
        tag.putByteArray("visual", visual);
        if (!icon.isEmpty()) {
            tag.putString("icon", icon);
        }
        return tag;
    }

    @Override
    public Packet<ClientGamePacketListener> getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }

    @Override
    public void handleUpdateTag(CompoundTag tag, HolderLookup.Provider registries) {
        readVisual(tag);
    }

    @Override
    public void onDataPacket(Connection net, ClientboundBlockEntityDataPacket pkt, HolderLookup.Provider registries) {
        readVisual(pkt.getTag());
    }

    /** Reads only what {@link #getUpdateTag} writes, so a client copy never loads contents. */
    public void readVisual(CompoundTag tag) {
        visual = tag.getByteArray("visual");
        icon = tag.getString("icon");
    }
}
