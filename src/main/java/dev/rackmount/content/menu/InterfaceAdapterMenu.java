package dev.rackmount.content.menu;

import dev.rackmount.content.RackmountMenus;
import dev.rackmount.content.blockentity.InterfaceAdapter;
import dev.rackmount.content.blockentity.InterfaceAdapter.Stock;
import dev.rackmount.packet.InterfaceStockPayload;
import dev.rackmount.storage.ChemicalBridge;
import dev.rackmount.storage.ChemicalKey;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.inventory.ContainerLevelAccess;
import net.minecraft.world.inventory.SimpleContainerData;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.material.Fluid;

/**
 * The Interface Adapter screen (DESIGN.md §3.1, §14.3): the import buffer (items can be taken out),
 * the buffered fluid, and 9 export slots. Clicking an export slot with an item makes it the filter
 * (a filled fluid container filters its fluid); an empty hand clears it. Amount and mode come in an
 * {@link InterfaceStockPayload}.
 */
public final class InterfaceAdapterMenu extends AbstractContainerMenu implements GhostMenu {

    public static final int BUFFER = InterfaceAdapter.BUFFER_SLOTS;
    public static final int STOCK = InterfaceAdapter.STOCK_SLOTS;
    public static final int FIRST_STOCK = BUFFER;
    public static final int STOCK_Y = 60;
    /** Default amount kept for a new fluid filter (one bucket). */
    private static final int BUCKET = 1000;

    // Data slots travel as 16 bits: amounts are split in two.
    private static final int DATA_PER_STOCK = 3; // amount low, amount high, flags
    private static final int DATA_FLUID = STOCK * DATA_PER_STOCK; // buffered fluid id (+1), amount low, high
    private static final int DATA_CHEMICAL = DATA_FLUID + 3; // buffered chemical raw id (+1), amount low, high
    private static final int DATA_COUNT = DATA_CHEMICAL + 3;
    private static final int FLAG_PUSH = 1;
    private static final int FLAG_FLUID = 2;

    private final ContainerData data;
    private final ContainerLevelAccess access;
    /** Server side only. */
    private final InterfaceAdapter rack;

    /** Server side. */
    public InterfaceAdapterMenu(int containerId, Inventory inventory, InterfaceAdapter rack) {
        this(containerId, inventory, rack.bufferView(), new Filters(rack), new ContainerData() {
            @Override
            public int get(int index) {
                if (index < DATA_FLUID) {
                    Stock s = rack.stock(index / DATA_PER_STOCK);
                    return switch (index % DATA_PER_STOCK) {
                        case 0 -> s.amount() & 0xFFFF;
                        case 1 -> (s.amount() >>> 16) & 0xFFFF;
                        default -> (s.pushAll() ? FLAG_PUSH : 0) | (s.fluid() ? FLAG_FLUID : 0);
                    };
                }
                if (index >= DATA_CHEMICAL) {
                    int amount = (int) Math.min(Integer.MAX_VALUE, rack.bufferedChemicalAmount());
                    return switch (index - DATA_CHEMICAL) {
                        case 0 -> rack.bufferedChemical().map(k -> ChemicalBridge.get().rawId(k) + 1).orElse(0) & 0xFFFF;
                        case 1 -> amount & 0xFFFF;
                        default -> (amount >>> 16) & 0xFFFF;
                    };
                }
                int amount = (int) Math.min(Integer.MAX_VALUE, rack.bufferedFluidAmount());
                return switch (index - DATA_FLUID) {
                    case 0 -> rack.bufferedFluid().map(k -> BuiltInRegistries.FLUID.getId(k.fluid()) + 1).orElse(0) & 0xFFFF;
                    case 1 -> amount & 0xFFFF;
                    default -> (amount >>> 16) & 0xFFFF;
                };
            }

            @Override
            public void set(int index, int value) {
            }

            @Override
            public int getCount() {
                return DATA_COUNT;
            }
        }, ContainerLevelAccess.create(rack.host().getLevel(), rack.host().getBlockPos()), rack);
    }

    /** Client side, from the open-screen packet. */
    public static InterfaceAdapterMenu client(int containerId, Inventory inventory, RegistryFriendlyByteBuf buf) {
        buf.readBlockPos();
        buf.readEnum(net.minecraft.core.Direction.class);
        return new InterfaceAdapterMenu(containerId, inventory, new SimpleContainer(BUFFER), new SimpleContainer(STOCK),
                new SimpleContainerData(DATA_COUNT), ContainerLevelAccess.NULL, null);
    }

    private InterfaceAdapterMenu(int containerId, Inventory inventory, Container buffer, Container filters, ContainerData data,
                              ContainerLevelAccess access, InterfaceAdapter rack) {
        super(RackmountMenus.INTERFACE_ADAPTER.get(), containerId);
        checkContainerSize(buffer, BUFFER);
        checkContainerSize(filters, STOCK);
        this.data = data;
        this.access = access;
        this.rack = rack;
        for (int i = 0; i < BUFFER; i++) {
            addSlot(new Slot(buffer, i, 8 + i * 18, 28) {
                @Override
                public boolean mayPlace(ItemStack stack) {
                    return false;
                }
            });
        }
        for (int i = 0; i < STOCK; i++) {
            addSlot(new Slot(filters, i, 8 + i * 18, STOCK_Y) {
                @Override
                public boolean mayPlace(ItemStack stack) {
                    return false;
                }

                @Override
                public boolean mayPickup(Player player) {
                    return false;
                }
            });
        }
        MenuLayout.addPlayerInventory(this::addSlot, inventory, 8, 124);
        addDataSlots(data);
    }

    // ---- client view ---------------------------------------------------------------------------------

    public int amount(int stock) {
        return (data.get(stock * DATA_PER_STOCK) & 0xFFFF) | ((data.get(stock * DATA_PER_STOCK + 1) & 0xFFFF) << 16);
    }

    public boolean pushAll(int stock) {
        return (data.get(stock * DATA_PER_STOCK + 2) & FLAG_PUSH) != 0;
    }

    public boolean fluid(int stock) {
        return (data.get(stock * DATA_PER_STOCK + 2) & FLAG_FLUID) != 0;
    }

    public ItemStack filter(int stock) {
        return slots.get(FIRST_STOCK + stock).getItem();
    }

    /** The buffered fluid, or null. */
    public Fluid bufferedFluid() {
        int id = data.get(DATA_FLUID) & 0xFFFF;
        return id == 0 ? null : BuiltInRegistries.FLUID.byId(id - 1);
    }

    public int bufferedFluidAmount() {
        return (data.get(DATA_FLUID + 1) & 0xFFFF) | ((data.get(DATA_FLUID + 2) & 0xFFFF) << 16);
    }

    /** The buffered chemical, if any (Mekanism). */
    public java.util.Optional<ChemicalKey> bufferedChemical() {
        int id = data.get(DATA_CHEMICAL) & 0xFFFF;
        return id == 0 ? java.util.Optional.empty() : ChemicalBridge.get().byRawId(id - 1);
    }

    public int bufferedChemicalAmount() {
        return (data.get(DATA_CHEMICAL + 1) & 0xFFFF) | ((data.get(DATA_CHEMICAL + 2) & 0xFFFF) << 16);
    }

    // ---- server edits --------------------------------------------------------------------------------

    @Override
    public void clicked(int slotId, int button, ClickType clickType, Player player) {
        if (slotId >= FIRST_STOCK && slotId < FIRST_STOCK + STOCK) {
            if (clickType == ClickType.PICKUP || clickType == ClickType.QUICK_MOVE) {
                setGhost(slotId, getCarried());
            }
            return; // filters are ghosts: nothing is moved
        }
        super.clicked(slotId, button, clickType, player);
    }

    @Override
    public boolean isGhostSlot(int slot) {
        return slot >= FIRST_STOCK && slot < FIRST_STOCK + STOCK;
    }

    /** Server side: sets an export filter, as clicking it with {@code stack} does (empty clears it). */
    @Override
    public void setGhost(int slot, ItemStack stack) {
        if (rack == null || !isGhostSlot(slot)) {
            return;
        }
        int stock = slot - FIRST_STOCK;
        if (stack.isEmpty()) {
            rack.setStock(stock, Stock.EMPTY);
        } else {
            boolean fluid = Stock.holdsContents(stack);
            rack.setStock(stock, new Stock(stack, fluid ? BUCKET : stack.getCount(), false, fluid));
        }
    }

    /** Server side: new amount and mode for a slot that has a filter. */
    public void edit(InterfaceStockPayload p) {
        if (rack == null || p.slot() < 0 || p.slot() >= STOCK) {
            return;
        }
        Stock old = rack.stock(p.slot());
        if (!old.isEmpty()) {
            rack.setStock(p.slot(), new Stock(old.filter(), p.amount(), p.pushAll(), p.fluid()));
        }
    }

    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        if (index >= BUFFER) {
            return ItemStack.EMPTY; // nothing goes into the buffer or the filters this way
        }
        Slot slot = slots.get(index);
        if (!slot.hasItem()) {
            return ItemStack.EMPTY;
        }
        ItemStack stack = slot.getItem();
        ItemStack original = stack.copy();
        if (!moveItemStackTo(stack, BUFFER + STOCK, slots.size(), true)) {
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
        return rack != null && rack.bufferView().stillValid(player); // the adapter is still there and in reach
    }

    /** The export filters as a read-only container, so the screen shows them like items. */
    private record Filters(InterfaceAdapter rack) implements Container {

        @Override
        public int getContainerSize() {
            return STOCK;
        }

        @Override
        public boolean isEmpty() {
            for (int i = 0; i < STOCK; i++) {
                if (!rack.stock(i).isEmpty()) {
                    return false;
                }
            }
            return true;
        }

        @Override
        public ItemStack getItem(int slot) {
            return rack.stock(slot).filter();
        }

        @Override
        public ItemStack removeItem(int slot, int amount) {
            return ItemStack.EMPTY;
        }

        @Override
        public ItemStack removeItemNoUpdate(int slot) {
            return ItemStack.EMPTY;
        }

        @Override
        public void setItem(int slot, ItemStack stack) {
        }

        @Override
        public void setChanged() {
        }

        @Override
        public boolean stillValid(Player player) {
            return true;
        }

        @Override
        public void clearContent() {
        }
    }
}
