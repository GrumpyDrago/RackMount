package dev.rackmount.content.blockentity;

import dev.rackmount.config.RackmountConfig;
import dev.rackmount.content.RackmountBlockEntities;
import dev.rackmount.content.block.InterfaceRackBlock;
import dev.rackmount.storage.ChemicalBridge;
import dev.rackmount.storage.ChemicalKey;
import dev.rackmount.storage.FluidKey;
import dev.rackmount.storage.ItemKey;
import dev.rackmount.world.NetworkManager;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.NonNullList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.FluidUtil;
import net.neoforged.neoforge.fluids.capability.IFluidHandler;
import net.neoforged.neoforge.items.IItemHandler;

/**
 * The Interface Rack (DESIGN.md §3.1, §14.3): the only place where a network exchanges items and
 * fluids with the world.
 *
 * <ul>
 * <li><b>Import:</b> from any side it takes items ({@link IItemHandler}, 9 slots) and one fluid
 * ({@link IFluidHandler}) into a small buffer, answering at once without asking the network
 * thread. The network's {@code InterfaceWork} empties the buffer into storage. Nothing can be
 * pulled out of the buffer through the capabilities; players can take items out in the screen.</li>
 * <li><b>Export:</b> 9 stock slots, each an item or fluid filter with an amount and a mode: keep
 * that many in the faced inventory, or push everything that fits.</li>
 * </ul>
 *
 * <p>Items in transit to storage are not in the buffer; what storage does not take comes back,
 * past the buffer's size if need be ({@code overflow}). The buffer and overflow are saved with the
 * rack and drop when it is broken. Main thread only; never ticks (CLAUDE.md rule 4).
 */
public final class InterfaceRackBlockEntity extends RackBlockEntity {

    /** Fixed screen layout (like the Storage Rack's 8 slots), not a balance number. */
    public static final int BUFFER_SLOTS = 9;
    public static final int STOCK_SLOTS = 9;

    /**
     * One export slot. {@code amount} is items or mB; it is the amount to keep unless {@code pushAll}.
     * {@code fluid} means "what the filter item holds": its fluid, or else its chemical (a Mekanism
     * chemical tank, DESIGN.md §12).
     */
    public record Stock(ItemStack filter, int amount, boolean pushAll, boolean fluid) {
        public static final Stock EMPTY = new Stock(ItemStack.EMPTY, 0, false, false);

        public Stock {
            filter = filter.isEmpty() ? ItemStack.EMPTY : filter.copyWithCount(1);
            amount = Math.max(0, amount);
            fluid = fluid && (fluidIn(filter).isPresent() || chemicalIn(filter).isPresent());
        }

        public boolean isEmpty() {
            return filter.isEmpty();
        }

        public Optional<ItemKey> itemKey() {
            return isEmpty() || fluid ? Optional.empty() : Optional.of(ItemKey.of(filter));
        }

        public Optional<FluidKey> fluidKey() {
            return fluid ? fluidIn(filter).map(FluidKey::of) : Optional.empty();
        }

        public Optional<ChemicalKey> chemicalKey() {
            return fluid && fluidIn(filter).isEmpty() ? chemicalIn(filter) : Optional.empty();
        }

        /** Whether the filter item holds a fluid or a chemical (the slot can be in contents mode). */
        public static boolean holdsContents(ItemStack stack) {
            return fluidIn(stack).isPresent() || chemicalIn(stack).isPresent();
        }

        /** The chemical a container item holds, if any (needs Mekanism). */
        public static Optional<ChemicalKey> chemicalIn(ItemStack stack) {
            return stack.isEmpty() ? Optional.empty()
                    : ChemicalBridge.get().contained(stack).map(ChemicalBridge.Amount::key);
        }

        /** The fluid a container item holds, if any. */
        public static Optional<FluidStack> fluidIn(ItemStack stack) {
            return stack.isEmpty() ? Optional.empty() : FluidUtil.getFluidContained(stack).filter(f -> !f.isEmpty());
        }
    }

    private final NonNullList<ItemStack> buffer = NonNullList.withSize(BUFFER_SLOTS, ItemStack.EMPTY);
    /** Items that came back from storage while the buffer had filled up again. */
    private final List<ItemStack> overflow = new ArrayList<>();
    /** Buffered fluid: normally one entry; more only if fluid came back while another was put in. */
    private final Map<FluidKey, Long> fluids = new LinkedHashMap<>();
    /** Buffered chemical, like {@link #fluids}. */
    private final Map<ChemicalKey, Long> chemicals = new LinkedHashMap<>();
    private final Stock[] stock = new Stock[STOCK_SLOTS];
    private final IItemHandler itemHandler = new Importer();
    private final IFluidHandler fluidHandler = new FluidImporter();
    private final Container bufferView = new BufferView();

    public InterfaceRackBlockEntity(BlockPos pos, BlockState state) {
        super(RackmountBlockEntities.INTERFACE_RACK.get(), pos, state, false);
        java.util.Arrays.fill(stock, Stock.EMPTY);
    }

    @Override
    public long draw() {
        return RackmountConfig.INTERFACE_RACK_IDLE.get();
    }

    @Override
    public int ports() {
        return RackmountConfig.INTERFACE_RACK_PORTS.get();
    }

    /** The side exports go to: the faced block. */
    public Direction facing() {
        return getBlockState().getValue(InterfaceRackBlock.FACING);
    }

    public IItemHandler itemHandler() {
        return itemHandler;
    }

    public IFluidHandler fluidHandler() {
        return fluidHandler;
    }

    /** The import buffer for the screen: items can be taken out, not put in. */
    public Container bufferView() {
        return bufferView;
    }

    // ---- import buffer (InterfaceWork) ---------------------------------------------------------------

    public boolean hasImports() {
        return !overflow.isEmpty() || !fluids.isEmpty() || !chemicals.isEmpty() || buffer.stream().anyMatch(s -> !s.isEmpty());
    }

    /** Takes everything out of the buffer to send it to storage. */
    public List<ItemStack> takeItems() {
        List<ItemStack> out = new ArrayList<>(overflow);
        overflow.clear();
        for (int i = 0; i < BUFFER_SLOTS; i++) {
            if (!buffer.get(i).isEmpty()) {
                out.add(buffer.get(i));
                buffer.set(i, ItemStack.EMPTY);
            }
        }
        if (!out.isEmpty()) {
            setChanged();
        }
        return out;
    }

    public Map<FluidKey, Long> takeFluids() {
        Map<FluidKey, Long> out = new LinkedHashMap<>(fluids);
        fluids.clear();
        if (!out.isEmpty()) {
            setChanged();
        }
        return out;
    }

    public Map<ChemicalKey, Long> takeChemicals() {
        Map<ChemicalKey, Long> out = new LinkedHashMap<>(chemicals);
        chemicals.clear();
        if (!out.isEmpty()) {
            setChanged();
        }
        return out;
    }

    /** Puts items back that storage did not take; never refuses (past the buffer goes to overflow). */
    public void giveBack(ItemStack stack) {
        if (stack.isEmpty()) {
            return;
        }
        ItemStack left = stack.copy();
        for (int i = 0; i < BUFFER_SLOTS && !left.isEmpty(); i++) {
            ItemStack s = buffer.get(i);
            if (s.isEmpty()) {
                buffer.set(i, left);
                left = ItemStack.EMPTY;
            } else if (ItemStack.isSameItemSameComponents(s, left)) {
                int n = Math.min(left.getCount(), s.getMaxStackSize() - s.getCount());
                if (n > 0) {
                    s.grow(n);
                    left.shrink(n);
                }
            }
        }
        if (!left.isEmpty()) {
            overflow.add(left);
        }
        setChanged();
    }

    public void giveBackFluid(FluidKey key, long amount) {
        if (amount > 0) {
            fluids.merge(key, amount, Long::sum);
            setChanged();
        }
    }

    public void giveBackChemical(ChemicalKey key, long amount) {
        if (amount > 0) {
            chemicals.merge(key, amount, Long::sum);
            setChanged();
        }
    }

    /**
     * Chemical import (the compat chemical handler calls this): one chemical at a time, up to
     * {@code chemicalBufferMb}. Returns how much went in, or would.
     */
    public long insertChemical(ChemicalKey key, long amount, boolean simulate) {
        if (amount <= 0 || (!chemicals.isEmpty() && (chemicals.size() > 1 || !chemicals.containsKey(key)))) {
            return 0;
        }
        long n = Math.max(0, Math.min(amount, RackmountConfig.INTERFACE_CHEMICAL_BUFFER_MB.get() - bufferedChemicalAmount()));
        if (n > 0 && !simulate) {
            chemicals.merge(key, n, Long::sum);
            setChanged();
        }
        return n;
    }

    public Optional<ChemicalKey> bufferedChemical() {
        return chemicals.keySet().stream().findFirst();
    }

    public long bufferedChemicalAmount() {
        return chemicals.values().stream().mapToLong(Long::longValue).sum();
    }

    /** Everything buffered (breaking the rack). */
    public List<ItemStack> removeAllItems() {
        return takeItems();
    }

    /** Buffered fluid, for the screen: the first fluid and the total amount. */
    public Optional<FluidKey> bufferedFluid() {
        return fluids.keySet().stream().findFirst();
    }

    public long bufferedFluidAmount() {
        return fluids.values().stream().mapToLong(Long::longValue).sum();
    }

    // ---- export settings -----------------------------------------------------------------------------

    public Stock stock(int slot) {
        return stock[slot];
    }

    public void setStock(int slot, Stock s) {
        stock[slot] = s == null ? Stock.EMPTY : s;
        setChanged();
        if (level instanceof ServerLevel serverLevel) {
            NetworkManager.get(serverLevel).interfaceChanged(worldPosition); // export again soon
        }
    }

    // ---- save ----------------------------------------------------------------------------------------

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        ContainerHelper.saveAllItems(tag, buffer, registries);
        ListTag over = new ListTag();
        for (ItemStack s : overflow) {
            over.add(s.save(registries));
        }
        tag.put("overflow", over);
        ListTag fl = new ListTag();
        var ops = registries.createSerializationContext(NbtOps.INSTANCE);
        fluids.forEach((k, v) -> FluidKey.CODEC.encodeStart(ops, k).result().ifPresent(t -> {
            CompoundTag e = new CompoundTag();
            e.put("key", t);
            e.putLong("amount", v);
            fl.add(e);
        }));
        tag.put("fluids", fl);
        ListTag ch = new ListTag();
        chemicals.forEach((k, v) -> {
            CompoundTag e = new CompoundTag();
            e.putString("key", k.id().toString());
            e.putLong("amount", v);
            ch.add(e);
        });
        tag.put("chemicals", ch);
        ListTag st = new ListTag();
        for (int i = 0; i < STOCK_SLOTS; i++) {
            Stock s = stock[i];
            if (s.isEmpty()) {
                continue;
            }
            CompoundTag e = new CompoundTag();
            e.putInt("slot", i);
            e.put("filter", s.filter().save(registries));
            e.putInt("amount", s.amount());
            e.putBoolean("push_all", s.pushAll());
            e.putBoolean("fluid", s.fluid());
            st.add(e);
        }
        tag.put("stock", st);
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        for (int i = 0; i < BUFFER_SLOTS; i++) {
            buffer.set(i, ItemStack.EMPTY);
        }
        ContainerHelper.loadAllItems(tag, buffer, registries);
        overflow.clear();
        for (Tag t : tag.getList("overflow", Tag.TAG_COMPOUND)) {
            ItemStack.parse(registries, t).ifPresent(overflow::add);
        }
        fluids.clear();
        var ops = registries.createSerializationContext(NbtOps.INSTANCE);
        for (Tag t : tag.getList("fluids", Tag.TAG_COMPOUND)) {
            CompoundTag e = (CompoundTag) t;
            FluidKey.CODEC.parse(ops, e.get("key")).result()
                    .ifPresent(k -> fluids.merge(k, e.getLong("amount"), Long::sum));
        }
        chemicals.clear();
        for (Tag t : tag.getList("chemicals", Tag.TAG_COMPOUND)) {
            CompoundTag e = (CompoundTag) t;
            net.minecraft.resources.ResourceLocation id = net.minecraft.resources.ResourceLocation.tryParse(e.getString("key"));
            if (id != null && e.getLong("amount") > 0) {
                chemicals.merge(new ChemicalKey(id), e.getLong("amount"), Long::sum);
            }
        }
        java.util.Arrays.fill(stock, Stock.EMPTY);
        for (Tag t : tag.getList("stock", Tag.TAG_COMPOUND)) {
            CompoundTag e = (CompoundTag) t;
            int slot = e.getInt("slot");
            if (slot >= 0 && slot < STOCK_SLOTS) {
                ItemStack filter = ItemStack.parseOptional(registries, e.getCompound("filter"));
                stock[slot] = new Stock(filter, e.getInt("amount"), e.getBoolean("push_all"), e.getBoolean("fluid"));
            }
        }
    }

    // ---- capabilities --------------------------------------------------------------------------------

    /** Import only: insert into the 9 buffer slots; nothing can be extracted. */
    private final class Importer implements IItemHandler {

        @Override
        public int getSlots() {
            return BUFFER_SLOTS;
        }

        @Override
        public ItemStack getStackInSlot(int slot) {
            return buffer.get(slot);
        }

        @Override
        public ItemStack insertItem(int slot, ItemStack stack, boolean simulate) {
            if (stack.isEmpty() || slot < 0 || slot >= BUFFER_SLOTS || !overflow.isEmpty()) {
                return stack; // overflow first has to go
            }
            ItemStack s = buffer.get(slot);
            int limit = Math.min(stack.getMaxStackSize(), getSlotLimit(slot));
            if (!s.isEmpty() && !ItemStack.isSameItemSameComponents(s, stack)) {
                return stack;
            }
            int room = limit - s.getCount();
            if (room <= 0) {
                return stack;
            }
            int n = Math.min(room, stack.getCount());
            if (!simulate) {
                if (s.isEmpty()) {
                    buffer.set(slot, stack.copyWithCount(n));
                } else {
                    s.grow(n);
                }
                setChanged();
            }
            return n == stack.getCount() ? ItemStack.EMPTY : stack.copyWithCount(stack.getCount() - n);
        }

        @Override
        public ItemStack extractItem(int slot, int amount, boolean simulate) {
            return ItemStack.EMPTY;
        }

        @Override
        public int getSlotLimit(int slot) {
            return 64;
        }

        @Override
        public boolean isItemValid(int slot, ItemStack stack) {
            return true;
        }
    }

    /** Import only: one tank of {@code fluidBufferMb}; nothing can be drained. */
    private final class FluidImporter implements IFluidHandler {

        @Override
        public int getTanks() {
            return 1;
        }

        @Override
        public FluidStack getFluidInTank(int tank) {
            return bufferedFluid().map(k -> k.toStack((int) Math.min(Integer.MAX_VALUE, bufferedFluidAmount())))
                    .orElse(FluidStack.EMPTY);
        }

        @Override
        public int getTankCapacity(int tank) {
            return RackmountConfig.INTERFACE_FLUID_BUFFER_MB.get();
        }

        @Override
        public boolean isFluidValid(int tank, FluidStack stack) {
            return true;
        }

        @Override
        public int fill(FluidStack resource, FluidAction action) {
            if (resource.isEmpty()) {
                return 0;
            }
            FluidKey key = FluidKey.of(resource);
            if (!fluids.isEmpty() && (fluids.size() > 1 || !fluids.containsKey(key))) {
                return 0; // one fluid at a time
            }
            long room = getTankCapacity(0) - bufferedFluidAmount();
            int n = (int) Math.max(0, Math.min(room, resource.getAmount()));
            if (n > 0 && action.execute()) {
                fluids.merge(key, (long) n, Long::sum);
                setChanged();
            }
            return n;
        }

        @Override
        public FluidStack drain(FluidStack resource, FluidAction action) {
            return FluidStack.EMPTY;
        }

        @Override
        public FluidStack drain(int maxDrain, FluidAction action) {
            return FluidStack.EMPTY;
        }
    }

    /** The buffer for the screen: take-only. */
    private final class BufferView implements Container {

        @Override
        public int getContainerSize() {
            return BUFFER_SLOTS;
        }

        @Override
        public boolean isEmpty() {
            return buffer.stream().allMatch(ItemStack::isEmpty);
        }

        @Override
        public ItemStack getItem(int slot) {
            return buffer.get(slot);
        }

        @Override
        public ItemStack removeItem(int slot, int amount) {
            ItemStack removed = ContainerHelper.removeItem(buffer, slot, amount);
            if (!removed.isEmpty()) {
                InterfaceRackBlockEntity.this.setChanged();
            }
            return removed;
        }

        @Override
        public ItemStack removeItemNoUpdate(int slot) {
            ItemStack removed = ContainerHelper.takeItem(buffer, slot);
            if (!removed.isEmpty()) {
                InterfaceRackBlockEntity.this.setChanged();
            }
            return removed;
        }

        @Override
        public void setItem(int slot, ItemStack stack) {
            buffer.set(slot, stack);
            InterfaceRackBlockEntity.this.setChanged();
        }

        @Override
        public boolean canPlaceItem(int slot, ItemStack stack) {
            return false;
        }

        @Override
        public void setChanged() {
            InterfaceRackBlockEntity.this.setChanged();
        }

        @Override
        public boolean stillValid(Player player) {
            return Container.stillValidBlockEntity(InterfaceRackBlockEntity.this, player);
        }

        @Override
        public void clearContent() {
            takeItems();
        }
    }
}
