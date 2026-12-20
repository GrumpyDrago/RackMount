package dev.rackmount.content.menu;

import java.util.function.Consumer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.Slot;

/** Shared slot layout. */
final class MenuLayout {

    private MenuLayout() {
    }

    /** The 27 inventory slots at ({@code x}, {@code y}) and the hotbar 58 pixels below. */
    static void addPlayerInventory(Consumer<Slot> addSlot, Inventory inventory, int x, int y) {
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 9; col++) {
                addSlot.accept(new Slot(inventory, 9 + row * 9 + col, x + col * 18, y + row * 18));
            }
        }
        for (int col = 0; col < 9; col++) {
            addSlot.accept(new Slot(inventory, col, x + col * 18, y + 58));
        }
    }
}
