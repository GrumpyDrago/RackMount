package dev.rackmount.content.blockentity;

import dev.rackmount.config.RackmountConfig;
import dev.rackmount.content.RackmountBlockEntities;
import dev.rackmount.content.item.BatteryModuleItem;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/**
 * The Battery Modules installed in a UPS Rack (DESIGN.md §6.2). Modules hold no energy themselves:
 * the network's pool does. Main thread only; never ticks.
 */
public final class UpsRackBlockEntity extends BlockEntity {

    private final List<ItemStack> modules = new ArrayList<>();

    public UpsRackBlockEntity(BlockPos pos, BlockState state) {
        super(RackmountBlockEntities.UPS_RACK.get(), pos, state);
    }

    public List<ItemStack> modules() {
        return List.copyOf(modules);
    }

    public boolean isFull() {
        return modules.size() >= RackmountConfig.UPS_MODULE_SLOTS.get();
    }

    /** Installs one module from {@code stack}. */
    public boolean insert(ItemStack stack) {
        if (isFull() || !(stack.getItem() instanceof BatteryModuleItem)) {
            return false;
        }
        modules.add(stack.copyWithCount(1));
        setChanged();
        return true;
    }

    /** Removes the last module installed, or returns an empty stack. */
    public ItemStack removeLast() {
        if (modules.isEmpty()) {
            return ItemStack.EMPTY;
        }
        ItemStack removed = modules.remove(modules.size() - 1);
        setChanged();
        return removed;
    }

    /** Removes every module (rack broken). */
    public List<ItemStack> removeAll() {
        List<ItemStack> all = List.copyOf(modules);
        modules.clear();
        setChanged();
        return all;
    }

    /** Energy capacity these modules add to the network pool. */
    public long capacity() {
        long sum = 0;
        for (ItemStack m : modules) {
            sum += capacityOf(m);
        }
        return sum;
    }

    public static long capacityOf(ItemStack module) {
        return module.getItem() instanceof BatteryModuleItem b ? b.capacity() : 0;
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        ListTag list = new ListTag();
        for (ItemStack m : modules) {
            list.add(m.save(registries));
        }
        tag.put("modules", list);
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        modules.clear();
        ListTag list = tag.getList("modules", Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            ItemStack stack = ItemStack.parseOptional(registries, list.getCompound(i));
            if (!stack.isEmpty()) {
                modules.add(stack);
            }
        }
    }
}