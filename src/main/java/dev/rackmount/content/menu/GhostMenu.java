package dev.rackmount.content.menu;

import net.minecraft.world.item.ItemStack;

/** A menu with ghost slots a recipe viewer may drop ingredients on (DESIGN.md §12). */
public interface GhostMenu {

    /** True for a slot (menu index) that takes a ghost copy. Both sides. */
    boolean isGhostSlot(int slot);

    /** Server side: sets the ghost slot to a copy of {@code stack} (empty clears it). */
    void setGhost(int slot, ItemStack stack);
}
