package dev.rackmount.content.blockentity;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;
import java.util.function.Predicate;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.NonNullList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.Container;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;

/**
 * Fixed one-item slots of a rack, as a container for its screen only (not a capability, so hoppers
 * and pipes cannot reach it). Main thread only.
 */
final class ModuleSlots implements Container {

    private final BlockEntity owner;
    private final NonNullList<ItemStack> items;
    private final Predicate<ItemStack>[] accepts;
    private final IntConsumer changed;

    @SafeVarargs
    ModuleSlots(BlockEntity owner, IntConsumer changed, Predicate<ItemStack>... accepts) {
        this.owner = owner;
        this.items = NonNullList.withSize(accepts.length, ItemStack.EMPTY);
        this.accepts = accepts;
        this.changed = changed;
    }

    List<ItemStack> stacks() {
        return items;
    }

    List<ItemStack> removeAll() {
        List<ItemStack> all = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            if (!items.get(i).isEmpty()) {
                all.add(items.get(i));
                items.set(i, ItemStack.EMPTY);
            }
        }
        owner.setChanged();
        return all;
    }

    void save(CompoundTag tag, String name, HolderLookup.Provider registries) {
        ListTag list = new ListTag();
        for (int i = 0; i < items.size(); i++) {
            if (!items.get(i).isEmpty()) {
                CompoundTag entry = (CompoundTag) items.get(i).save(registries);
                entry.putByte("slot", (byte) i);
                list.add(entry);
            }
        }
        tag.put(name, list);
    }

    void load(CompoundTag tag, String name, HolderLookup.Provider registries) {
        for (int i = 0; i < items.size(); i++) {
            items.set(i, ItemStack.EMPTY);
        }
        ListTag list = tag.getList(name, Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            CompoundTag entry = list.getCompound(i);
            int slot = entry.getByte("slot");
            if (slot >= 0 && slot < items.size()) {
                items.set(slot, ItemStack.parseOptional(registries, entry));
            }
        }
    }

    @Override
    public int getContainerSize() {
        return items.size();
    }

    @Override
    public boolean isEmpty() {
        return items.stream().allMatch(ItemStack::isEmpty);
    }

    @Override
    public ItemStack getItem(int slot) {
        return items.get(slot);
    }

    @Override
    public ItemStack removeItem(int slot, int amount) {
        ItemStack removed = ContainerHelper.removeItem(items, slot, amount);
        if (!removed.isEmpty()) {
            owner.setChanged();
            changed.accept(slot);
        }
        return removed;
    }

    @Override
    public ItemStack removeItemNoUpdate(int slot) {
        ItemStack removed = ContainerHelper.takeItem(items, slot);
        if (!removed.isEmpty()) {
            owner.setChanged();
            changed.accept(slot);
        }
        return removed;
    }

    @Override
    public void setItem(int slot, ItemStack stack) {
        items.set(slot, stack);
        owner.setChanged();
        changed.accept(slot);
    }

    @Override
    public int getMaxStackSize() {
        return 1;
    }

    @Override
    public boolean canPlaceItem(int slot, ItemStack stack) {
        return accepts[slot].test(stack);
    }

    @Override
    public void setChanged() {
        owner.setChanged();
    }

    @Override
    public boolean stillValid(Player player) {
        return Container.stillValidBlockEntity(owner, player);
    }

    @Override
    public void clearContent() {
        removeAll();
        changed.accept(-1);
    }
}
