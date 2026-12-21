package dev.rackmount.content.blockentity;

import dev.rackmount.config.RackmountConfig;
import dev.rackmount.content.RackmountBlockEntities;
import dev.rackmount.content.item.StorageServerItem;
import dev.rackmount.world.NetworkManager;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.NonNullList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;

/**
 * A Storage Rack (DESIGN.md §3.1): up to {@value #SLOTS} Storage Servers. The servers hold only their
 * UUID; their contents are mounted in the network (§8.2). Critical by default (§6.4). Main thread
 * only; never ticks.
 *
 * <p>The server slots are not a {@link Container} of this block entity, so hoppers and other mods'
 * pipes cannot reach them; only the rack screen can.
 */
public final class StorageRackBlockEntity extends RackBlockEntity {

    /** Slot count; fixed because the rack screen is laid out for it (a layout constant, not balance). */
    public static final int SLOTS = 8;
    public static final int MIN_STORAGE_PRIORITY = -99;
    public static final int MAX_STORAGE_PRIORITY = 99;

    private final NonNullList<ItemStack> servers = NonNullList.withSize(SLOTS, ItemStack.EMPTY);
    private final ServerSlotState[] states = new ServerSlotState[SLOTS];
    private final Slots slots = new Slots();
    private int storagePriority;

    public StorageRackBlockEntity(BlockPos pos, BlockState state) {
        super(RackmountBlockEntities.STORAGE_RACK.get(), pos, state, true);
        Arrays.fill(states, ServerSlotState.OFFLINE);
    }

    @Override
    public long draw() {
        long draw = RackmountConfig.STORAGE_RACK_IDLE.get();
        for (ItemStack stack : servers) {
            if (stack.getItem() instanceof StorageServerItem server) {
                draw += server.idleDraw();
            }
        }
        return draw;
    }

    @Override
    public int ports() {
        return RackmountConfig.STORAGE_RACK_PORTS.get();
    }

    /** The server slots, for the rack screen. */
    public Container slots() {
        return slots;
    }

    public ItemStack server(int slot) {
        return servers.get(slot);
    }

    /** Inserts go to higher storage priority first, extracts come from lower first (DESIGN.md §8.4). */
    public int storagePriority() {
        return storagePriority;
    }

    public void setStoragePriority(int priority) {
        storagePriority = Math.clamp(priority, MIN_STORAGE_PRIORITY, MAX_STORAGE_PRIORITY);
        setChanged();
        if (level instanceof ServerLevel serverLevel) {
            NetworkManager.get(serverLevel).markStorageDirty(worldPosition);
        }
    }

    public ServerSlotState slotState(int slot) {
        if (servers.get(slot).isEmpty()) {
            return ServerSlotState.EMPTY;
        }
        return states[slot];
    }

    /** Set by the network manager (display only). */
    public void setSlotStates(ServerSlotState[] newStates) {
        System.arraycopy(newStates, 0, states, 0, SLOTS);
        syncVisual();
    }

    /** One byte per bay: its {@link ServerSlotState} (Phase 23). */
    @Override
    protected byte[] visualState() {
        byte[] out = new byte[SLOTS];
        for (int i = 0; i < SLOTS; i++) {
            out[i] = (byte) slotState(i).ordinal();
        }
        return out;
    }

    /** Takes every server out (rack broken). The network unmounts them on its rebuild. */
    public List<ItemStack> removeAll() {
        List<ItemStack> all = new ArrayList<>();
        for (int i = 0; i < SLOTS; i++) {
            if (!servers.get(i).isEmpty()) {
                all.add(servers.get(i));
                servers.set(i, ItemStack.EMPTY);
            }
        }
        setChanged();
        return all;
    }

    private void serversChanged() {
        setChanged();
        syncVisual();
        if (level instanceof ServerLevel serverLevel) {
            NetworkManager manager = NetworkManager.get(serverLevel);
            manager.markStorageDirty(worldPosition);
            manager.markPowerDirty(worldPosition); // servers draw power
        }
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        ListTag list = new ListTag();
        for (int i = 0; i < SLOTS; i++) {
            if (!servers.get(i).isEmpty()) {
                CompoundTag entry = (CompoundTag) servers.get(i).save(registries);
                entry.putByte("slot", (byte) i);
                list.add(entry);
            }
        }
        tag.put("servers", list);
        tag.putInt("storage_priority", storagePriority);
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        for (int i = 0; i < SLOTS; i++) {
            servers.set(i, ItemStack.EMPTY);
        }
        ListTag list = tag.getList("servers", Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            CompoundTag entry = list.getCompound(i);
            int slot = entry.getByte("slot");
            if (slot >= 0 && slot < SLOTS) {
                servers.set(slot, ItemStack.parseOptional(registries, entry));
            }
        }
        storagePriority = Math.clamp(tag.getInt("storage_priority"), MIN_STORAGE_PRIORITY, MAX_STORAGE_PRIORITY);
    }

    /** The rack's server slots as a container for its screen. Accepts only Storage Servers, one per slot. */
    private final class Slots implements Container {

        @Override
        public int getContainerSize() {
            return SLOTS;
        }

        @Override
        public boolean isEmpty() {
            return servers.stream().allMatch(ItemStack::isEmpty);
        }

        @Override
        public ItemStack getItem(int slot) {
            return servers.get(slot);
        }

        @Override
        public ItemStack removeItem(int slot, int amount) {
            ItemStack removed = ContainerHelper.removeItem(servers, slot, amount);
            if (!removed.isEmpty()) {
                serversChanged();
            }
            return removed;
        }

        @Override
        public ItemStack removeItemNoUpdate(int slot) {
            ItemStack removed = ContainerHelper.takeItem(servers, slot);
            if (!removed.isEmpty()) {
                serversChanged();
            }
            return removed;
        }

        @Override
        public void setItem(int slot, ItemStack stack) {
            if (level != null && !level.isClientSide && stack.getItem() instanceof StorageServerItem) {
                StorageServerItem.ensureId(stack); // a new server gets its id here (DESIGN.md §8.2)
            }
            servers.set(slot, stack);
            serversChanged();
        }

        @Override
        public int getMaxStackSize() {
            return 1;
        }

        @Override
        public boolean canPlaceItem(int slot, ItemStack stack) {
            return stack.getItem() instanceof StorageServerItem;
        }

        @Override
        public void setChanged() {
            StorageRackBlockEntity.this.setChanged();
        }

        @Override
        public boolean stillValid(Player player) {
            return Container.stillValidBlockEntity(StorageRackBlockEntity.this, player);
        }

        @Override
        public void clearContent() {
            removeAll();
            serversChanged();
        }
    }
}
