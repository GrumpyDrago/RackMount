package dev.rackmount.content.blockentity;

import dev.rackmount.config.RackmountConfig;
import dev.rackmount.content.RackmountBlockEntities;
import dev.rackmount.content.item.MachineServerItem;
import dev.rackmount.data.ServerType;
import dev.rackmount.data.ServerTypes;
import dev.rackmount.storage.ChemicalKey;
import dev.rackmount.storage.FluidKey;
import dev.rackmount.world.NetworkManager;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.NonNullList;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;

/**
 * A Machine Rack (DESIGN.md §3.1, §7): one Machine Server, {@value #INPUTS} input slots and
 * {@value #OUTPUTS} output slots. Players fill the inputs and take the outputs in its screen; the
 * Interface Adapters may later do the same. Hoppers and pipes cannot reach the slots (§14.3).
 *
 * <p>It never ticks (CLAUDE.md rule 4): its network's thread keeps time and energy, and the main
 * thread ({@code world/MachineWork}) takes inputs and adds outputs here, in one step per operation,
 * after checking both. Main thread only.
 */
public final class MachineRackBlockEntity extends RackBlockEntity {

    /** Slot layout (fixed: the rack screen is laid out for it). */
    public static final int SERVER = 0;
    public static final int INPUTS = 3;
    public static final int OUTPUTS = 4;
    public static final int FIRST_INPUT = 1;
    public static final int FIRST_OUTPUT = FIRST_INPUT + INPUTS;
    public static final int SLOTS = FIRST_OUTPUT + OUTPUTS;

    private final NonNullList<ItemStack> items = NonNullList.withSize(SLOTS, ItemStack.EMPTY);
    private final Slots slots = new Slots();
    private boolean autoSleep = true;
    /** The stonecutter output chosen in the screen, or null. */
    private Item selected;
    /**
     * Chemical tank (DESIGN.md §12): what the server's recipes take besides items. The network keeps
     * it topped up; {@code MachineWork} takes from it in the same step as the items.
     */
    private ChemicalKey tankKey;
    private long tankAmount;
    /**
     * Fluid tanks (DESIGN.md §7.3): what the server's recipes take (kept topped up by the network)
     * and what they give (emptied into the network's fluid storage). One fluid each.
     */
    private FluidKey fluidKey;
    private long fluidAmount;
    private FluidKey fluidOutKey;
    private long fluidOutAmount;

    // Shown in the screen; set by the network manager, not saved.
    private MachineStatus status = MachineStatus.OFFLINE;
    private int progress;
    private long groupOverhead;
    private int groupId = -1;

    public MachineRackBlockEntity(BlockPos pos, BlockState state) {
        super(RackmountBlockEntities.MACHINE_RACK.get(), pos, state, false);
    }

    /** Idle draw of the server type (times the energy multiplier) plus the group overhead. */
    @Override
    public long draw() {
        return idleDraw() + groupOverhead;
    }

    /** Idle draw of the server type, or the config fallback with no (known) server. */
    public long idleDraw() {
        return type().map(t -> Math.round(t.idleEnergyPerTick() * RackmountConfig.ENERGY_MULTIPLIER.get()))
                .orElse(RackmountConfig.MACHINE_RACK_IDLE.get());
    }

    @Override
    public int ports() {
        return RackmountConfig.MACHINE_RACK_PORTS.get();
    }

    public Container slots() {
        return slots;
    }

    public ItemStack server() {
        return items.get(SERVER);
    }

    public Optional<ResourceLocation> typeId() {
        return MachineServerItem.typeId(server());
    }

    /** The loaded type of the installed server (server side). */
    public Optional<ServerType> type() {
        return typeId().flatMap(ServerTypes::get);
    }

    /** Copies of the input slots, in order. */
    public List<ItemStack> inputs() {
        List<ItemStack> out = new ArrayList<>(INPUTS);
        for (int i = 0; i < INPUTS; i++) {
            out.add(items.get(FIRST_INPUT + i).copy());
        }
        return out;
    }

    /** Copies of the output slots, in order. */
    public List<ItemStack> outputs() {
        List<ItemStack> out = new ArrayList<>(OUTPUTS);
        for (int i = 0; i < OUTPUTS; i++) {
            out.add(items.get(FIRST_OUTPUT + i).copy());
        }
        return out;
    }

    /**
     * Main thread, from {@code MachineWork}: replaces the input and output slots in one step (the
     * caller checked the whole operation on copies first).
     */
    public void replaceInputsAndOutputs(List<ItemStack> inputs, List<ItemStack> outputs) {
        for (int i = 0; i < INPUTS; i++) {
            items.set(FIRST_INPUT + i, inputs.get(i));
        }
        for (int i = 0; i < OUTPUTS; i++) {
            items.set(FIRST_OUTPUT + i, outputs.get(i));
        }
        setChanged();
    }

    /** The tank's chemical, if it holds any. */
    public Optional<ChemicalKey> tankKey() {
        return tankAmount > 0 ? Optional.ofNullable(tankKey) : Optional.empty();
    }

    public long tankAmount() {
        return tankKey == null ? 0 : tankAmount;
    }

    /** Main thread, from {@code MachineWork}: the tank now holds {@code amount} of {@code key}. */
    public void setTank(ChemicalKey key, long amount) {
        this.tankKey = amount > 0 ? key : null;
        this.tankAmount = amount > 0 ? amount : 0;
        setChanged();
    }

    /** The fluid tank's fluid, if it holds any. */
    public Optional<FluidKey> fluidKey() {
        return fluidAmount > 0 ? Optional.ofNullable(fluidKey) : Optional.empty();
    }

    public long fluidAmount() {
        return fluidKey == null ? 0 : fluidAmount;
    }

    /** Main thread, from {@code MachineWork}: the fluid tank now holds {@code amount} of {@code key}. */
    public void setFluid(FluidKey key, long amount) {
        this.fluidKey = amount > 0 ? key : null;
        this.fluidAmount = amount > 0 ? amount : 0;
        setChanged();
    }

    /** The fluid output tank's fluid, if it holds any. */
    public Optional<FluidKey> fluidOutKey() {
        return fluidOutAmount > 0 ? Optional.ofNullable(fluidOutKey) : Optional.empty();
    }

    public long fluidOutAmount() {
        return fluidOutKey == null ? 0 : fluidOutAmount;
    }

    /** Main thread, from {@code MachineWork}: the fluid output tank now holds {@code amount} of {@code key}. */
    public void setFluidOut(FluidKey key, long amount) {
        this.fluidOutKey = amount > 0 ? key : null;
        this.fluidOutAmount = amount > 0 ? amount : 0;
        setChanged();
    }

    /** Empties both fluid tanks (rack broken): what they held, by fluid. */
    public java.util.Map<FluidKey, Long> takeFluids() {
        java.util.Map<FluidKey, Long> out = new java.util.HashMap<>();
        fluidKey().ifPresent(k -> out.merge(k, fluidAmount, Long::sum));
        fluidOutKey().ifPresent(k -> out.merge(k, fluidOutAmount, Long::sum));
        setFluid(null, 0);
        setFluidOut(null, 0);
        return out;
    }

    public boolean autoSleep() {
        return autoSleep;
    }

    public void setAutoSleep(boolean autoSleep) {
        this.autoSleep = autoSleep;
        setChanged();
        notifyManager(false);
    }

    public Item selected() {
        return selected;
    }

    public void setSelected(Item selected) {
        this.selected = selected;
        setChanged();
        notifyManager(false);
    }

    /** Main thread on the server: what its network shows now (asked, not pushed; DESIGN.md §16.6). */
    public MachineStatus status() {
        return shown().map(dev.rackmount.world.NetworkManager.MachineShown::status).orElse(status);
    }

    /** 0..1000. */
    public int progress() {
        return shown().map(dev.rackmount.world.NetworkManager.MachineShown::progress).orElse(progress);
    }

    private java.util.Optional<dev.rackmount.world.NetworkManager.MachineShown> shown() {
        return level instanceof net.minecraft.server.level.ServerLevel serverLevel && !isRemoved()
                ? NetworkManager.get(serverLevel).machineShown(worldPosition) : java.util.Optional.empty();
    }

    public int groupId() {
        return groupId;
    }

    /** Set by the network manager when no running network runs the rack (display only). */
    public void show(MachineStatus status, int progress) {
        this.status = status;
        this.progress = progress;
    }

    /** Set by the network manager: the group this rack is in (-1: none) and its share of the group overhead. */
    public void setGroup(int groupId, long overhead) {
        boolean power = overhead != groupOverhead;
        this.groupId = groupId;
        this.groupOverhead = overhead;
        if (power && level instanceof ServerLevel serverLevel) {
            NetworkManager.get(serverLevel).markPowerDirty(worldPosition);
        }
    }

    /** Empties the tank (rack broken): what it held, by chemical. */
    public java.util.Map<ChemicalKey, Long> takeTank() {
        java.util.Map<ChemicalKey, Long> out = tankKey == null || tankAmount <= 0 ? java.util.Map.of()
                : java.util.Map.of(tankKey, tankAmount);
        setTank(null, 0);
        return out;
    }

    /** Takes everything out (rack broken). */
    public List<ItemStack> removeAll() {
        List<ItemStack> all = new ArrayList<>();
        for (int i = 0; i < SLOTS; i++) {
            if (!items.get(i).isEmpty()) {
                all.add(items.get(i));
                items.set(i, ItemStack.EMPTY);
            }
        }
        setChanged();
        return all;
    }

    private void notifyManager(boolean serverChanged) {
        if (level instanceof ServerLevel serverLevel) {
            NetworkManager manager = NetworkManager.get(serverLevel);
            manager.markMachineDirty(worldPosition);
            if (serverChanged) {
                manager.markPowerDirty(worldPosition); // the server type sets the idle draw
            }
        }
    }

    private void slotChanged(int slot) {
        setChanged();
        notifyManager(slot == SERVER);
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        ContainerHelper.saveAllItems(tag, items, registries);
        tag.putBoolean("auto_sleep", autoSleep);
        if (selected != null) {
            tag.putString("selected", BuiltInRegistries.ITEM.getKey(selected).toString());
        }
        if (tankKey != null && tankAmount > 0) {
            tag.putString("tank", tankKey.id().toString());
            tag.putLong("tank_amount", tankAmount);
        }
        var ops = registries.createSerializationContext(net.minecraft.nbt.NbtOps.INSTANCE);
        saveFluid(tag, "fluid", fluidKey(), fluidAmount, ops);
        saveFluid(tag, "fluid_out", fluidOutKey(), fluidOutAmount, ops);
    }

    private static void saveFluid(CompoundTag tag, String name, Optional<FluidKey> key, long amount,
                                  com.mojang.serialization.DynamicOps<net.minecraft.nbt.Tag> ops) {
        key.flatMap(k -> FluidKey.CODEC.encodeStart(ops, k).result()).ifPresent(t -> {
            tag.put(name, t);
            tag.putLong(name + "_amount", amount);
        });
    }

    /** A saved fluid tank; a fluid that no longer exists is kept as unreadable (logged), never silently dropped. */
    private static FluidKey loadFluid(CompoundTag tag, String name, com.mojang.serialization.DynamicOps<net.minecraft.nbt.Tag> ops) {
        if (!tag.contains(name) || tag.getLong(name + "_amount") <= 0) {
            return null;
        }
        return FluidKey.CODEC.parse(ops, tag.get(name)).resultOrPartial(err -> com.mojang.logging.LogUtils.getLogger()
                .warn("Machine Rack fluid tank '{}' could not be read and is emptied: {}", name, err)).orElse(null);
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        for (int i = 0; i < SLOTS; i++) {
            items.set(i, ItemStack.EMPTY);
        }
        ContainerHelper.loadAllItems(tag, items, registries);
        autoSleep = !tag.contains("auto_sleep") || tag.getBoolean("auto_sleep");
        selected = null;
        if (tag.contains("selected")) {
            ResourceLocation id = ResourceLocation.tryParse(tag.getString("selected"));
            if (id != null && BuiltInRegistries.ITEM.containsKey(id)) {
                selected = BuiltInRegistries.ITEM.get(id);
            }
        }
        ResourceLocation tank = ResourceLocation.tryParse(tag.getString("tank"));
        tankKey = tank != null && tag.getLong("tank_amount") > 0 ? new ChemicalKey(tank) : null;
        tankAmount = tankKey == null ? 0 : tag.getLong("tank_amount");
        var ops = registries.createSerializationContext(net.minecraft.nbt.NbtOps.INSTANCE);
        fluidKey = loadFluid(tag, "fluid", ops);
        fluidAmount = fluidKey == null ? 0 : tag.getLong("fluid_amount");
        fluidOutKey = loadFluid(tag, "fluid_out", ops);
        fluidOutAmount = fluidOutKey == null ? 0 : tag.getLong("fluid_out_amount");
    }

    /** The rack's slots as a container for its screen. Slot 0 takes one Machine Server. */
    private final class Slots implements Container {

        @Override
        public int getContainerSize() {
            return SLOTS;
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
                slotChanged(slot);
            }
            return removed;
        }

        @Override
        public ItemStack removeItemNoUpdate(int slot) {
            ItemStack removed = ContainerHelper.takeItem(items, slot);
            if (!removed.isEmpty()) {
                slotChanged(slot);
            }
            return removed;
        }

        @Override
        public void setItem(int slot, ItemStack stack) {
            items.set(slot, stack);
            slotChanged(slot);
        }

        @Override
        public boolean canPlaceItem(int slot, ItemStack stack) {
            if (slot == SERVER) {
                return stack.getItem() instanceof MachineServerItem;
            }
            return slot < FIRST_OUTPUT; // outputs take nothing from players
        }

        @Override
        public void setChanged() {
            MachineRackBlockEntity.this.setChanged();
        }

        @Override
        public boolean stillValid(Player player) {
            return Container.stillValidBlockEntity(MachineRackBlockEntity.this, player);
        }

        @Override
        public void clearContent() {
            removeAll();
            slotChanged(SERVER);
        }
    }
}
