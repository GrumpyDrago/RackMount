package dev.rackmount.world;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Containers;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;

/** Handing items back to players on the main thread. Never loses an item: what does not fit is dropped. */
final class Transfers {

    private Transfers() {
    }

    /**
     * Gives {@code stack} to {@code player}: onto the cursor if {@code toCursor} and {@code menu} is
     * still open, then into the inventory, and drops the rest at the player's feet. A player who has
     * left gets it dropped where they were.
     */
    static void give(ServerPlayer player, AbstractContainerMenu menu, ItemStack stack, boolean toCursor) {
        if (stack.isEmpty()) {
            return;
        }
        if (player.isRemoved() || player.hasDisconnected()) {
            Containers.dropItemStack(player.serverLevel(), player.getX(), player.getY(), player.getZ(), stack);
            return;
        }
        if (toCursor && player.containerMenu == menu) {
            ItemStack carried = menu.getCarried();
            if (carried.isEmpty()) {
                int n = Math.min(stack.getCount(), stack.getMaxStackSize());
                menu.setCarried(stack.split(n));
            } else if (ItemStack.isSameItemSameComponents(carried, stack)) {
                int n = Math.min(stack.getCount(), carried.getMaxStackSize() - carried.getCount());
                if (n > 0) {
                    carried.grow(n);
                    stack.shrink(n);
                }
            }
        }
        if (!stack.isEmpty()) {
            player.getInventory().placeItemBackInInventory(stack);
        }
    }
}
