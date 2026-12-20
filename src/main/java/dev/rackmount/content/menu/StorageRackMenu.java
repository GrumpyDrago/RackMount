package dev.rackmount.content.menu;

import dev.rackmount.content.RackmountBlocks;
import dev.rackmount.content.RackmountMenus;
import dev.rackmount.content.blockentity.ServerSlotState;
import dev.rackmount.content.blockentity.StorageRackBlockEntity;
import dev.rackmount.content.item.StorageServerItem;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.inventory.ContainerLevelAccess;
import net.minecraft.world.inventory.SimpleContainerData;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

/**
 * The Storage Rack screen (DESIGN.md §3.1): 8 server slots with their state, the rack's storage
 * priority, and the player inventory. Button ids: 0 = priority -1, 1 = +1, 2 = -10, 3 = +10.
 */
public final class StorageRackMenu extends AbstractContainerMenu {

    public static final int SLOTS = StorageRackBlockEntity.SLOTS;
    private static final int DATA_PRIORITY = SLOTS;
    private static final int[] PRIORITY_STEPS = {-1, 1, -10, 10};

    private final Container servers;
    private final ContainerData data;
    private final ContainerLevelAccess access;
    /** Server side only. */
    private final StorageRackBlockEntity rack;

    /** Server side. */
    public StorageRackMenu(int containerId, Inventory inventory, StorageRackBlockEntity rack) {
        this(containerId, inventory, rack.slots(), new ContainerData() {
            @Override
            public int get(int index) {
                return index < SLOTS ? rack.slotState(index).ordinal() : rack.storagePriority();
            }

            @Override
            public void set(int index, int value) {
            }

            @Override
            public int getCount() {
                return SLOTS + 1;
            }
        }, ContainerLevelAccess.create(rack.getLevel(), rack.getBlockPos()), rack);
    }

    /** Client side, from the open-screen packet. */
    public static StorageRackMenu client(int containerId, Inventory inventory, RegistryFriendlyByteBuf buf) {
        buf.readBlockPos();
        return new StorageRackMenu(containerId, inventory, new SimpleContainer(SLOTS), new SimpleContainerData(SLOTS + 1),
                ContainerLevelAccess.NULL, null);
    }

    private StorageRackMenu(int containerId, Inventory inventory, Container servers, ContainerData data,
                            ContainerLevelAccess access, StorageRackBlockEntity rack) {
        super(RackmountMenus.STORAGE_RACK.get(), containerId);
        checkContainerSize(servers, SLOTS);
        this.servers = servers;
        this.data = data;
        this.access = access;
        this.rack = rack;
        for (int i = 0; i < SLOTS; i++) {
            addSlot(new ServerSlot(servers, i, 53 + (i % 4) * 18, 26 + (i / 4) * 18));
        }
        MenuLayout.addPlayerInventory(this::addSlot, inventory, 8, 84);
        addDataSlots(data);
    }

    public ServerSlotState slotState(int slot) {
        return servers.getItem(slot).isEmpty() ? ServerSlotState.EMPTY : ServerSlotState.byId(data.get(slot));
    }

    public int storagePriority() {
        return (short) data.get(DATA_PRIORITY);
    }

    @Override
    public boolean clickMenuButton(Player player, int id) {
        if (id < 0 || id >= PRIORITY_STEPS.length) {
            return false;
        }
        if (rack != null) {
            rack.setStoragePriority(rack.storagePriority() + PRIORITY_STEPS[id]);
        }
        return true;
    }

    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        Slot slot = slots.get(index);
        if (!slot.hasItem()) {
            return ItemStack.EMPTY;
        }
        ItemStack stack = slot.getItem();
        ItemStack original = stack.copy();
        boolean moved = index < SLOTS
                ? moveItemStackTo(stack, SLOTS, slots.size(), true)
                : moveItemStackTo(stack, 0, SLOTS, false);
        if (!moved) {
            return ItemStack.EMPTY;
        }
        if (stack.isEmpty()) {
            slot.setByPlayer(ItemStack.EMPTY);
        } else {
            slot.setChanged();
        }
        return original;
    }

    @Override
    public boolean stillValid(Player player) {
        return stillValid(access, player, RackmountBlocks.STORAGE_RACK.get());
    }

    /** Takes only Storage Servers, one per slot. */
    private static final class ServerSlot extends Slot {
        ServerSlot(Container container, int index, int x, int y) {
            super(container, index, x, y);
        }

        @Override
        public boolean mayPlace(ItemStack stack) {
            return stack.getItem() instanceof StorageServerItem;
        }

        @Override
        public int getMaxStackSize() {
            return 1;
        }
    }
}
