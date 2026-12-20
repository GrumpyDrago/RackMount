package dev.rackmount.content.menu;

import dev.rackmount.content.RackmountBlocks;
import dev.rackmount.content.RackmountMenus;
import dev.rackmount.content.blockentity.ComputeRackBlockEntity;
import dev.rackmount.content.blockentity.PatternRackBlockEntity;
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
import net.minecraft.world.level.block.Block;

/**
 * The Pattern Rack and Compute Rack screens (DESIGN.md §3.1): the rack's one-item slots and the
 * player inventory.
 *
 * <ul>
 * <li>Pattern Rack: 9 pattern slots; data 0 = pattern priority; buttons 0..3 = priority -1, +1,
 * -10, +10.</li>
 * <li>Compute Rack: 4 Memory then 4 Co-processor slots; data 0 = running jobs, 1 = parallel jobs,
 * 2 = memory per job (capped for display).</li>
 * </ul>
 */
public final class ModuleRackMenu extends AbstractContainerMenu {

    public enum Kind { PATTERN, COMPUTE }

    private static final int[] PRIORITY_STEPS = {-1, 1, -10, 10};

    private final Kind kind;
    private final Container rackSlots;
    private final ContainerData data;
    private final ContainerLevelAccess access;
    private final PatternRackBlockEntity patternRack;

    /** Server side: a Pattern Rack. */
    public static ModuleRackMenu pattern(int containerId, Inventory inventory, PatternRackBlockEntity rack) {
        return new ModuleRackMenu(Kind.PATTERN, containerId, inventory, rack.slots(), new ContainerData() {
            @Override
            public int get(int index) {
                return rack.patternPriority();
            }

            @Override
            public void set(int index, int value) {
            }

            @Override
            public int getCount() {
                return 1;
            }
        }, ContainerLevelAccess.create(rack.getLevel(), rack.getBlockPos()), rack);
    }

    /** Server side: a Compute Rack. */
    public static ModuleRackMenu compute(int containerId, Inventory inventory, ComputeRackBlockEntity rack) {
        return new ModuleRackMenu(Kind.COMPUTE, containerId, inventory, rack.slots(), new ContainerData() {
            @Override
            public int get(int index) {
                return switch (index) {
                    case 0 -> rack.runningJobs();
                    case 1 -> rack.parallel();
                    default -> (int) Math.min(Short.MAX_VALUE * 2L, rack.memory() / 100); // hundreds, fits a short
                };
            }

            @Override
            public void set(int index, int value) {
            }

            @Override
            public int getCount() {
                return 3;
            }
        }, ContainerLevelAccess.create(rack.getLevel(), rack.getBlockPos()), null);
    }

    public static ModuleRackMenu patternClient(int containerId, Inventory inventory, RegistryFriendlyByteBuf buf) {
        buf.readBlockPos();
        return new ModuleRackMenu(Kind.PATTERN, containerId, inventory, clientSlots(Kind.PATTERN),
                new SimpleContainerData(1), ContainerLevelAccess.NULL, null);
    }

    public static ModuleRackMenu computeClient(int containerId, Inventory inventory, RegistryFriendlyByteBuf buf) {
        buf.readBlockPos();
        return new ModuleRackMenu(Kind.COMPUTE, containerId, inventory, clientSlots(Kind.COMPUTE),
                new SimpleContainerData(3), ContainerLevelAccess.NULL, null);
    }

    /** The client's copy of the slots, with the rack's rules (so the client predicts placements right). */
    private static Container clientSlots(Kind kind) {
        int n = kind == Kind.PATTERN ? PatternRackBlockEntity.SLOTS : ComputeRackBlockEntity.SLOTS;
        return new SimpleContainer(n) {
            @Override
            public boolean canPlaceItem(int slot, ItemStack stack) {
                if (kind == Kind.PATTERN) {
                    return dev.rackmount.content.item.EncodedPatternItem.pattern(stack).isPresent();
                }
                var want = slot < ComputeRackBlockEntity.MEMORY_SLOTS ? dev.rackmount.content.item.ComputeModuleItem.Kind.MEMORY
                        : dev.rackmount.content.item.ComputeModuleItem.Kind.COPROCESSOR;
                return stack.getItem() instanceof dev.rackmount.content.item.ComputeModuleItem m && m.kind() == want;
            }
        };
    }

    private ModuleRackMenu(Kind kind, int containerId, Inventory inventory, Container rackSlots, ContainerData data,
                           ContainerLevelAccess access, PatternRackBlockEntity patternRack) {
        super(kind == Kind.PATTERN ? RackmountMenus.PATTERN_RACK.get() : RackmountMenus.COMPUTE_RACK.get(), containerId);
        this.kind = kind;
        this.rackSlots = rackSlots;
        this.data = data;
        this.access = access;
        this.patternRack = patternRack;
        int n = rackSlots.getContainerSize();
        for (int i = 0; i < n; i++) {
            int x = kind == Kind.PATTERN ? 62 + (i % 3) * 18
                    : (i < ComputeRackBlockEntity.MEMORY_SLOTS ? 8 + i * 18 : 98 + (i - ComputeRackBlockEntity.MEMORY_SLOTS) * 18);
            int y = kind == Kind.PATTERN ? 17 + (i / 3) * 18 : 28;
            addSlot(new OneItemSlot(rackSlots, i, x, y));
        }
        MenuLayout.addPlayerInventory(this::addSlot, inventory, 8, 84);
        addDataSlots(data);
    }

    public Kind kind() {
        return kind;
    }

    public int rackSlotCount() {
        return rackSlots.getContainerSize();
    }

    public int patternPriority() {
        return (short) data.get(0);
    }

    public int runningJobs() {
        return data.get(0);
    }

    public int parallel() {
        return data.get(1);
    }

    public long memory() {
        return (data.get(2) & 0xFFFF) * 100L;
    }

    @Override
    public boolean clickMenuButton(Player player, int id) {
        if (kind != Kind.PATTERN || id < 0 || id >= PRIORITY_STEPS.length) {
            return false;
        }
        if (patternRack != null) {
            patternRack.setPatternPriority(patternRack.patternPriority() + PRIORITY_STEPS[id]);
        }
        return true;
    }

    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        Slot slot = slots.get(index);
        if (!slot.hasItem()) {
            return ItemStack.EMPTY;
        }
        int n = rackSlotCount();
        ItemStack stack = slot.getItem();
        ItemStack original = stack.copy();
        boolean moved = index < n ? moveItemStackTo(stack, n, slots.size(), true) : moveItemStackTo(stack, 0, n, false);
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
        Block block = kind == Kind.PATTERN ? RackmountBlocks.PATTERN_RACK.get() : RackmountBlocks.COMPUTE_RACK.get();
        return stillValid(access, player, block);
    }

    /** One item per slot, only what the rack accepts there. */
    private static final class OneItemSlot extends Slot {
        OneItemSlot(Container container, int index, int x, int y) {
            super(container, index, x, y);
        }

        @Override
        public boolean mayPlace(ItemStack stack) {
            return container.canPlaceItem(getContainerSlot(), stack);
        }

        @Override
        public int getMaxStackSize() {
            return 1;
        }
    }
}
