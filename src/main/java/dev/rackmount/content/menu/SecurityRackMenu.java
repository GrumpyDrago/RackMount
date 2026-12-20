package dev.rackmount.content.menu;

import dev.rackmount.content.RackmountBlocks;
import dev.rackmount.content.RackmountMenus;
import dev.rackmount.content.block.SecurityRackBlock;
import dev.rackmount.content.blockentity.SecurityRackBlockEntity;
import dev.rackmount.content.item.AccessCardItem;
import dev.rackmount.core.security.Permission;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerLevelAccess;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

/**
 * The Security Rack screen (DESIGN.md §10): 18 Access Card slots and, for the selected card, one
 * toggle per permission. Button id = {@code slot * BUTTONS_PER_SLOT + permission ordinal}. Only the
 * owner (or a bypassing operator) can open it.
 */
public final class SecurityRackMenu extends AbstractContainerMenu {

    public static final int SLOTS = SecurityRackBlockEntity.SLOTS;
    public static final int BUTTONS_PER_SLOT = 8;

    private final ContainerLevelAccess access;
    /** Server side only. */
    private final SecurityRackBlockEntity rack;
    private final String ownerName;

    /** Server side. */
    public SecurityRackMenu(int containerId, Inventory inventory, SecurityRackBlockEntity rack) {
        this(containerId, inventory, rack.slots(), ContainerLevelAccess.create(rack.getLevel(), rack.getBlockPos()), rack,
                rack.owner().map(o -> o.name()).orElse(""));
    }

    /** Client side, from the open-screen packet. */
    public static SecurityRackMenu client(int containerId, Inventory inventory, RegistryFriendlyByteBuf buf) {
        buf.readBlockPos();
        String owner = buf.readUtf();
        return new SecurityRackMenu(containerId, inventory, new SimpleContainer(SLOTS), ContainerLevelAccess.NULL, null, owner);
    }

    private SecurityRackMenu(int containerId, Inventory inventory, Container cards, ContainerLevelAccess access,
                             SecurityRackBlockEntity rack, String ownerName) {
        super(RackmountMenus.SECURITY_RACK.get(), containerId);
        checkContainerSize(cards, SLOTS);
        this.access = access;
        this.rack = rack;
        this.ownerName = ownerName;
        for (int i = 0; i < SLOTS; i++) {
            addSlot(new Slot(cards, i, 8 + (i % 9) * 18, 18 + (i / 9) * 18) {
                @Override
                public boolean mayPlace(ItemStack stack) {
                    return AccessCardItem.holder(stack).isPresent();
                }

                @Override
                public int getMaxStackSize() {
                    return 1;
                }
            });
        }
        MenuLayout.addPlayerInventory(this::addSlot, inventory, 8, 84);
    }

    public String ownerName() {
        return ownerName;
    }

    @Override
    public boolean clickMenuButton(Player player, int id) {
        int slot = id / BUTTONS_PER_SLOT;
        int perm = id % BUTTONS_PER_SLOT;
        if (slot < 0 || slot >= SLOTS || perm >= Permission.values().length) {
            return false;
        }
        if (rack != null) {
            if (!(player instanceof ServerPlayer sp) || !SecurityRackBlock.mayEdit(sp, rack)) {
                return false;
            }
            rack.toggle(slot, Permission.values()[perm]);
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
                : AccessCardItem.holder(stack).isPresent() && moveItemStackTo(stack, 0, SLOTS, false);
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
        return stillValid(access, player, RackmountBlocks.SECURITY_RACK.get());
    }
}
