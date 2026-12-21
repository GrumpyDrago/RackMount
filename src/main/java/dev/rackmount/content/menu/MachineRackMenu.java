package dev.rackmount.content.menu;

import dev.rackmount.content.RackmountBlocks;
import dev.rackmount.content.RackmountMenus;
import dev.rackmount.content.blockentity.MachineRackBlockEntity;
import dev.rackmount.content.blockentity.MachineStatus;
import dev.rackmount.content.item.MachineServerItem;
import dev.rackmount.data.ServerType;
import dev.rackmount.processing.MachineHandler.Layout;
import dev.rackmount.processing.MachineHandlers;
import java.util.List;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.inventory.ContainerLevelAccess;
import net.minecraft.world.inventory.SimpleContainerData;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/**
 * The Machine Rack screen (DESIGN.md §3.1, §7): server slot, the input, output and upgrade slots of
 * the rack's layout (§7.6), status and progress, Auto Sleep / Always Ready, and the chosen output for
 * servers that need one (stonecutter). A factory (§7.8) shows a column per lane and an auto-sort
 * toggle. Button ids: 0 = toggle sleep mode, 1 = previous output, 2 = next output, 3 = toggle sorting. The layout travels with the open-screen packet; when it changes (another server
 * went in) the screen is opened again with the new one.
 */
public final class MachineRackMenu extends AbstractContainerMenu {

    public static final int BUTTON_SLEEP = 0;
    public static final int BUTTON_PREVIOUS = 1;
    public static final int BUTTON_NEXT = 2;
    public static final int BUTTON_SORT = 3;

    /** Panel width: room for a 3x3 grid, two output columns and an upgrade column. */
    public static final int WIDTH = 196;
    public static final int INVENTORY_X = 18;
    public static final int UPGRADE_X = 170;
    private static final int DATA_STATUS = 0;
    private static final int DATA_PROGRESS = 1;
    private static final int DATA_SELECTED = 2;
    private static final int DATA_AUTO_SLEEP = 3;
    private static final int DATA_GROUP = 4;
    private static final int DATA_TANK_ID = 5; // chemical raw id + 1 (0: empty)
    private static final int DATA_TANK_LOW = 6;
    private static final int DATA_TANK_HIGH = 7;
    private static final int DATA_TANK_FILL = 8; // 0..1000 of the configured tank
    private static final int DATA_FLUID = 9; // fluid tank: fluid raw id + 1, amount low, high, fill (4 slots)
    private static final int DATA_FLUID_OUT = 13; // fluid output tank, the same 4 slots
    private static final int DATA_AUTO_SORT = 17;
    private static final int DATA_LANES = 18; // each lane's progress 0..1000 (MAX_LANES slots)
    private static final int DATA_COUNT = DATA_LANES + Layout.MAX_LANES;
    /** "No item" in the 16-bit selected-output data slot. */
    private static final int NONE = 0xFFFF;

    private final ContainerData data;
    private final ContainerLevelAccess access;
    /** Server side only. */
    private final MachineRackBlockEntity rack;
    private final Layout layout;
    /** Menu slots that are the rack's (server, inputs, outputs, upgrades); the player's follow. */
    private final int rackSlots;
    private final Player player;
    private boolean reopening;

    /** Server side. */
    public MachineRackMenu(int containerId, Inventory inventory, MachineRackBlockEntity rack) {
        this(containerId, inventory, rack.slots(), rack.layout(), new ContainerData() {
            @Override
            public int get(int index) {
                return switch (index) {
                    case DATA_STATUS -> rack.status().ordinal();
                    case DATA_PROGRESS -> rack.progress();
                    case DATA_SELECTED -> rack.selected() == null ? NONE : BuiltInRegistries.ITEM.getId(rack.selected()) & NONE;
                    case DATA_AUTO_SLEEP -> rack.autoSleep() ? 1 : 0;
                    case DATA_GROUP -> rack.groupId();
                    case DATA_AUTO_SORT -> rack.autoSort() ? 1 : 0;
                    case DATA_TANK_ID -> rack.tankKey().map(k -> dev.rackmount.storage.ChemicalBridge.get().rawId(k) + 1)
                            .orElse(0) & NONE;
                    case DATA_TANK_LOW -> (int) Math.min(Integer.MAX_VALUE, rack.tankAmount()) & 0xFFFF;
                    case DATA_TANK_HIGH -> ((int) Math.min(Integer.MAX_VALUE, rack.tankAmount()) >>> 16) & 0xFFFF;
                    case DATA_TANK_FILL -> (int) Math.min(1000, rack.tankAmount() * 1000
                            / Math.max(1, dev.rackmount.config.RackmountConfig.MACHINE_CHEMICAL_TANK_MB.get()));
                    default -> index >= DATA_LANES ? rack.laneProgress(index - DATA_LANES)
                            : index >= DATA_FLUID_OUT
                            ? fluidData(index - DATA_FLUID_OUT, rack.fluidOutKey(), rack.fluidOutAmount(),
                                    dev.rackmount.config.RackmountConfig.MACHINE_FLUID_OUTPUT_MB.get())
                            : index >= DATA_FLUID
                            ? fluidData(index - DATA_FLUID, rack.fluidKey(), rack.fluidAmount(),
                                    dev.rackmount.config.RackmountConfig.MACHINE_FLUID_TANK_MB.get())
                            : 0;
                };
            }

            @Override
            public void set(int index, int value) {
            }

            @Override
            public int getCount() {
                return DATA_COUNT;
            }
        }, ContainerLevelAccess.create(rack.getLevel(), rack.getBlockPos()), rack);
    }

    /** Server side: what the open-screen packet carries after the rack's position. */
    public static void writeOpen(RegistryFriendlyByteBuf buf, MachineRackBlockEntity rack) {
        buf.writeBlockPos(rack.getBlockPos());
        Layout.STREAM_CODEC.encode(buf, rack.layout());
    }

    /** Client side, from the open-screen packet. */
    public static MachineRackMenu client(int containerId, Inventory inventory, RegistryFriendlyByteBuf buf) {
        buf.readBlockPos();
        Layout layout = Layout.STREAM_CODEC.decode(buf);
        return new MachineRackMenu(containerId, inventory, new SimpleContainer(MachineRackBlockEntity.SLOTS), layout,
                new SimpleContainerData(DATA_COUNT), ContainerLevelAccess.NULL, null);
    }

    /** Panel size and where the player's inventory starts. */
    public record Geometry(int width, int height, int inventoryX, int inventoryY) {
    }

    /** Left edge of a factory's first lane column. */
    public static final int LANES_X = 42;

    /** The panel for {@code layout}: the usual one, or a wider and taller one for a factory's lanes. */
    public static Geometry geometry(Layout layout) {
        if (!layout.isFactory()) {
            return new Geometry(WIDTH, 166, INVENTORY_X, 84);
        }
        int width = Math.max(WIDTH, upgradeX(layout) + (layout.upgrades().isEmpty() ? 0 : 18) + 8);
        int bottom = laneOutputY(layout) + layout.outputs() * 18;
        int inventoryY = Math.max(106, bottom + 14); // room for the sleep and sort buttons on the left
        return new Geometry(width, inventoryY + 82, (width - 162) / 2, inventoryY);
    }

    /** Top of a factory's output rows; its lane progress bars sit just above. */
    public static int laneOutputY(Layout layout) {
        return 17 + layout.inputs() * 18 + 10;
    }

    /** The upgrade column: right of the lanes in a factory. */
    public static int upgradeX(Layout layout) {
        return layout.isFactory() ? LANES_X + layout.lanes() * 18 + 8 : UPGRADE_X;
    }

    /** Where input {@code i} of {@code count} sits: a column of up to three, else a 3-wide grid. */
    public static int[] inputPos(int i, int count) {
        if (count <= 3) {
            return new int[] {60, 35 + (2 * i - (count - 1)) * 9};
        }
        return new int[] {42 + (i % 3) * 18, 17 + (i / 3) * 18};
    }

    /** Where output {@code i} of {@code count} sits: a row of up to two, else two by two. */
    public static int[] outputPos(int i, int count) {
        if (count <= 2) {
            return new int[] {137 + (2 * i - (count - 1)) * 9, 35};
        }
        return new int[] {128 + (i % 2) * 18, 26 + (i / 2) * 18};
    }

    /** Input slot {@code i} (of all) in {@code layout}: a factory's lane columns, else as {@link #inputPos}. */
    public static int[] inputAt(Layout layout, int i) {
        if (!layout.isFactory()) {
            return inputPos(i, layout.inputSlots());
        }
        int laneSlots = layout.inputs() * layout.lanes();
        if (i >= laneSlots) {
            return new int[] {8, 39 + (i - laneSlots) * 18}; // shared inputs under the server
        }
        return new int[] {LANES_X + (i / layout.inputs()) * 18, 17 + (i % layout.inputs()) * 18};
    }

    /** Output slot {@code i} (of all) in {@code layout}. */
    public static int[] outputAt(Layout layout, int i) {
        if (!layout.isFactory()) {
            return outputPos(i, layout.outputSlots());
        }
        return new int[] {LANES_X + (i / layout.outputs()) * 18, laneOutputY(layout) + (i % layout.outputs()) * 18};
    }

    private MachineRackMenu(int containerId, Inventory inventory, Container slots, Layout layout, ContainerData data,
                            ContainerLevelAccess access, MachineRackBlockEntity rack) {
        super(RackmountMenus.MACHINE_RACK.get(), containerId);
        checkContainerSize(slots, MachineRackBlockEntity.SLOTS);
        this.data = data;
        this.access = access;
        this.rack = rack;
        this.layout = layout;
        this.player = inventory.player;
        addSlot(new Slot(slots, MachineRackBlockEntity.SERVER, 8, 17) {
            @Override
            public boolean mayPlace(ItemStack stack) {
                return stack.getItem() instanceof MachineServerItem;
            }

            @Override
            public int getMaxStackSize() {
                return 1;
            }
        });
        for (int i = 0; i < layout.inputSlots(); i++) {
            int[] at = inputAt(layout, i);
            addSlot(new Slot(slots, MachineRackBlockEntity.FIRST_INPUT + i, at[0], at[1]));
        }
        for (int i = 0; i < layout.outputSlots(); i++) {
            int[] at = outputAt(layout, i);
            addSlot(new Slot(slots, MachineRackBlockEntity.FIRST_OUTPUT + i, at[0], at[1]) {
                @Override
                public boolean mayPlace(ItemStack stack) {
                    return false;
                }
            });
        }
        for (int i = 0; i < layout.upgrades().size(); i++) {
            int max = layout.upgrades().get(i).max();
            addSlot(new Slot(slots, MachineRackBlockEntity.FIRST_UPGRADE + i, upgradeX(layout), 17 + i * 18) {
                @Override
                public boolean mayPlace(ItemStack stack) {
                    return container.canPlaceItem(getContainerSlot(), stack);
                }

                @Override
                public int getMaxStackSize() {
                    return max;
                }

                @Override
                public int getMaxStackSize(ItemStack stack) {
                    return Math.min(max, stack.getMaxStackSize());
                }
            });
        }
        rackSlots = this.slots.size();
        Geometry g = geometry(layout);
        MenuLayout.addPlayerInventory(this::addSlot, inventory, g.inventoryX(), g.inventoryY());
        addDataSlots(data);
    }

    /** The slots this screen shows (DESIGN.md §7.6). */
    public Layout layout() {
        return layout;
    }

    /** Menu slots that are the rack's: server, inputs, outputs, upgrades. */
    public int rackSlots() {
        return rackSlots;
    }

    /** Server: another server changed the rack's layout, so the screen opens again with the new one. */
    @Override
    public void broadcastChanges() {
        super.broadcastChanges();
        if (rack != null && !reopening && !rack.layout().equals(layout)
                && player instanceof net.minecraft.server.level.ServerPlayer serverPlayer && !rack.isRemoved()) {
            reopening = true;
            serverPlayer.server.execute(() -> {
                if (serverPlayer.containerMenu == this && !rack.isRemoved()) {
                    dev.rackmount.content.block.MachineRackBlock.open(serverPlayer, rack);
                }
            });
        }
    }

    public MachineStatus status() {
        return MachineStatus.byId(data.get(DATA_STATUS));
    }

    /** 0..1. */
    public float progress() {
        return Math.clamp(data.get(DATA_PROGRESS) / 1000f, 0f, 1f);
    }

    /** The chosen output (stonecutter), or null. */
    public Item selected() {
        int id = data.get(DATA_SELECTED) & NONE; // data slots travel as 16 bits
        return id == NONE ? null : BuiltInRegistries.ITEM.byId(id);
    }

    public boolean autoSleep() {
        return data.get(DATA_AUTO_SLEEP) != 0;
    }

    public boolean autoSort() {
        return data.get(DATA_AUTO_SORT) != 0;
    }

    /** 0..1: lane {@code lane}'s progress. */
    public float laneProgress(int lane) {
        return lane < Layout.MAX_LANES ? Math.clamp(data.get(DATA_LANES + lane) / 1000f, 0f, 1f) : 0f;
    }

    /** Server: one of a fluid tank's 4 data slots (fluid id + 1, amount low, amount high, fill 0..1000). */
    private static int fluidData(int part, java.util.Optional<dev.rackmount.storage.FluidKey> key, long amount, int capacity) {
        int clamped = (int) Math.min(Integer.MAX_VALUE, amount);
        return switch (part) {
            case 0 -> key.map(k -> BuiltInRegistries.FLUID.getId(k.fluid()) + 1).orElse(0) & NONE;
            case 1 -> clamped & 0xFFFF;
            case 2 -> (clamped >>> 16) & 0xFFFF;
            case 3 -> (int) Math.min(1000, amount * 1000 / Math.max(1, capacity));
            default -> 0;
        };
    }

    /** The fluid in the fluid tank ({@code out}: the output tank), if any. */
    public java.util.Optional<net.minecraft.world.level.material.Fluid> fluid(boolean out) {
        int id = data.get(out ? DATA_FLUID_OUT : DATA_FLUID) & NONE;
        return id == 0 ? java.util.Optional.empty() : java.util.Optional.of(BuiltInRegistries.FLUID.byId(id - 1));
    }

    public int fluidAmount(boolean out) {
        int base = out ? DATA_FLUID_OUT : DATA_FLUID;
        return (data.get(base + 1) & 0xFFFF) | ((data.get(base + 2) & 0xFFFF) << 16);
    }

    /** 0..1 of the configured fluid tank ({@code out}: the output tank). */
    public float fluidFill(boolean out) {
        return Math.clamp(data.get((out ? DATA_FLUID_OUT : DATA_FLUID) + 3) / 1000f, 0f, 1f);
    }

    /** The chemical in the tank, if any. */
    public java.util.Optional<dev.rackmount.storage.ChemicalKey> tankChemical() {
        int id = data.get(DATA_TANK_ID) & NONE;
        return id == 0 ? java.util.Optional.empty() : dev.rackmount.storage.ChemicalBridge.get().byRawId(id - 1);
    }

    public int tankAmount() {
        return (data.get(DATA_TANK_LOW) & 0xFFFF) | ((data.get(DATA_TANK_HIGH) & 0xFFFF) << 16);
    }

    /** 0..1 of the configured tank. */
    public float tankFill() {
        return Math.clamp(data.get(DATA_TANK_FILL) / 1000f, 0f, 1f);
    }

    /** The group id, or -1. */
    public int groupId() {
        return (short) data.get(DATA_GROUP);
    }

    @Override
    public boolean clickMenuButton(Player player, int id) {
        if (rack == null) {
            return id >= BUTTON_SLEEP && id <= BUTTON_SORT;
        }
        switch (id) {
            case BUTTON_SLEEP -> rack.setAutoSleep(!rack.autoSleep());
            case BUTTON_SORT -> rack.setAutoSort(!rack.autoSort());
            case BUTTON_PREVIOUS, BUTTON_NEXT -> cycleOutput(id == BUTTON_NEXT ? 1 : -1);
            default -> {
                return false;
            }
        }
        return true;
    }

    /** Server side: moves the chosen output through what the current inputs can make. */
    private void cycleOutput(int step) {
        if (!(rack.getLevel() instanceof ServerLevel level) || rack.type().isEmpty()) {
            return;
        }
        ServerType type = rack.type().get();
        List<ItemStack> choices = MachineHandlers.get(type.handler())
                .map(h -> h.choices(type, rack.inputs(), level)).orElse(List.of());
        if (choices.isEmpty()) {
            return;
        }
        int at = -1;
        for (int i = 0; i < choices.size(); i++) {
            if (rack.selected() != null && choices.get(i).is(rack.selected())) {
                at = i;
            }
        }
        int next = at < 0 ? (step > 0 ? 0 : choices.size() - 1) : Math.floorMod(at + step, choices.size());
        rack.setSelected(choices.get(next).getItem());
    }

    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        Slot slot = slots.get(index);
        if (!slot.hasItem()) {
            return ItemStack.EMPTY;
        }
        ItemStack stack = slot.getItem();
        ItemStack original = stack.copy();
        boolean moved;
        int firstUpgrade = 1 + layout.inputSlots() + layout.outputSlots();
        if (index < rackSlots) {
            moved = moveItemStackTo(stack, rackSlots, slots.size(), true);
        } else if (stack.getItem() instanceof MachineServerItem) {
            moved = moveItemStackTo(stack, 0, 1, false);
        } else {
            moved = false;
            for (int i = firstUpgrade; i < rackSlots && !moved; i++) {
                if (slots.get(i).mayPlace(stack)) {
                    moved = moveItemStackTo(stack, i, i + 1, false); // upgrades go to their slot first
                }
            }
            if (!moved) {
                moved = moveItemStackTo(stack, 1, 1 + layout.inputSlots(), false);
            }
        }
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
        return stillValid(access, player, RackmountBlocks.MACHINE_RACK.get());
    }
}
