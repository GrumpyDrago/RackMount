package dev.rackmount.processing;

import dev.rackmount.data.ServerType;
import dev.rackmount.storage.ChemicalKey;
import dev.rackmount.storage.FluidKey;
import dev.rackmount.storage.ItemKey;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/**
 * Adapts one kind of recipe for Machine Racks (DESIGN.md §7.3). Main thread only (CLAUDE.md rule 1):
 * it reads the level's recipe manager. The network thread only ever sees the result's duration and
 * a token.
 */
public interface MachineHandler {

    /**
     * One input the operation takes: {@code count} of exactly {@code key}, from input slot
     * {@code slot} only, or from any input slot ({@code -1}). A grid recipe (the Assembler) takes one
     * item from each of its grid slots, so its pattern stays in place for the next operation.
     */
    record Need(ItemKey key, int count, int slot) {
        public Need(ItemKey key, int count) {
            this(key, count, -1);
        }
    }

    /**
     * The chemical one operation takes from the rack's tank (mB, DESIGN.md §12).
     *
     * @param perTick the recipe takes it every tick (Mekanism's per-tick usage), so upgrades that
     *                change the time or the chemical use scale it (DESIGN.md §7.7)
     */
    record ChemicalNeed(ChemicalKey key, long amount, boolean perTick) {
        public ChemicalNeed {
            amount = Math.max(1, amount);
        }

        public ChemicalNeed(ChemicalKey key, long amount) {
            this(key, amount, false);
        }
    }

    /**
     * An amount of a fluid (mB): what one operation takes from the rack's fluid tank, or puts in its
     * fluid output tank (DESIGN.md §7.3).
     */
    record FluidAmount(FluidKey key, long amount) {
        public FluidAmount {
            amount = Math.max(1, amount);
        }
    }

    /**
     * What a handler may know about fluids when it picks a recipe.
     *
     * @param inTank  the fluid in the rack's tank, or null: recipes using it come first
     * @param missing fluids the network did not have lately: recipes using them come last
     */
    record Fluids(FluidKey inTank, Set<FluidKey> missing) {
        public static final Fluids NONE = new Fluids(null, Set.of());

        public Fluids {
            missing = Set.copyOf(missing);
        }
    }

    /** An output given only with probability {@code chance} (0..1) per operation, like a byproduct. */
    record Chance(ItemStack stack, double chance) {
        public Chance {
            stack = stack.copy();
            chance = Math.max(0, Math.min(1, chance));
        }
    }

    /**
     * What a handler may know about chemicals when it picks a recipe.
     *
     * @param inTank  the chemical in the rack's tank, or null: recipes using it come first
     * @param missing chemicals the network did not have lately: recipes using them come last
     */
    record Chemicals(ChemicalKey inTank, Set<ChemicalKey> missing) {
        public static final Chemicals NONE = new Chemicals(null, Set.of());

        public Chemicals {
            missing = Set.copyOf(missing);
        }
    }

    /**
     * One operation a rack can run.
     *
     * @param token    identifies recipe and inputs (progress survives while it stays the same)
     * @param needs    what one operation takes
     * @param outputs  what one operation gives (copies are handed out)
     * @param duration ticks per operation at speed 1
     * @param chemical the chemical one operation takes, or null
     * @param chances  outputs given only by chance (room is kept for them all the same)
     * @param fluid    the fluid one operation takes from the rack's fluid tank, or null
     * @param fluidOutputs fluids one operation gives into the rack's fluid output tank (at most one fluid)
     */
    record Operation(long token, List<Need> needs, List<ItemStack> outputs, int duration, ChemicalNeed chemical,
                     List<Chance> chances, FluidAmount fluid, List<FluidAmount> fluidOutputs) {
        public Operation {
            needs = List.copyOf(needs);
            outputs = outputs.stream().map(ItemStack::copy).toList();
            duration = Math.max(1, duration);
            chances = List.copyOf(chances);
            fluidOutputs = List.copyOf(fluidOutputs);
            if (fluidOutputs.stream().map(FluidAmount::key).distinct().count() > 1) {
                throw new IllegalArgumentException("an operation gives at most one fluid: " + fluidOutputs);
            }
        }

        public Operation(long token, List<Need> needs, List<ItemStack> outputs, int duration, ChemicalNeed chemical,
                         List<Chance> chances) {
            this(token, needs, outputs, duration, chemical, chances, null, List.of());
        }

        /** The fluid one operation gives, or null. */
        public FluidAmount fluidOutput() {
            if (fluidOutputs.isEmpty()) {
                return null;
            }
            long total = fluidOutputs.stream().mapToLong(FluidAmount::amount).sum();
            return new FluidAmount(fluidOutputs.get(0).key(), total);
        }

        public Operation(long token, List<Need> needs, List<ItemStack> outputs, int duration) {
            this(token, needs, outputs, duration, null, List.of());
        }
    }

    /**
     * An upgrade slot of a machine (DESIGN.md §7.7): what kind of item it takes (also its name in
     * the screen, {@code upgrade.<namespace>.<path>}) and how many.
     *
     * @param tool a tool slot (Phase 22, such as the Slice'n'Splice's axe and shears): it takes any
     *             mod's item the handler accepts, as the machine does. Tools are not upgrades, so
     *             hard rule 12 does not apply to them; they wear by use ({@link #wear}).
     */
    record UpgradeSlot(net.minecraft.resources.ResourceLocation kind, int max, boolean tool) {
        public UpgradeSlot {
            max = Math.max(1, Math.min(64, max));
        }

        public UpgradeSlot(net.minecraft.resources.ResourceLocation kind, int max) {
            this(kind, max, false);
        }

        /**
         * Whether {@code stack} may go in the slot at all: an upgrade slot takes only its own mod's
         * items (the item id has the kind's namespace; DESIGN.md §7.7, hard rule 12), a tool slot any
         * mod's. Checked for every slot, above each handler's own test, so one mod's upgrades never
         * act on another mod's Machine Server.
         */
        public boolean ownMod(ItemStack stack) {
            return !stack.isEmpty() && (tool
                    || net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem()).getNamespace().equals(kind.getNamespace()));
        }
    }

    /**
     * A machine's slots (DESIGN.md §7.6): as many input and output slots as the machine the server
     * simulates, and its upgrade slots. Slots the network supplies (fuel, energy, chemical and fluid
     * containers) are left out. Fixed per handler (and machine), never from data.
     *
     * <p>A factory (§7.8) has {@code lanes} lanes, each with {@code inputs} inputs and {@code outputs}
     * outputs of its own, plus {@code sharedInputs} inputs every lane uses (a Combining Factory's
     * extra slot). The rack's input slots are lane 0's, lane 1's, ..., then the shared ones; its
     * output slots lane 0's, lane 1's, ...
     */
    record Layout(int inputs, int outputs, List<UpgradeSlot> upgrades, int lanes, int sharedInputs) {
        public static final int MAX_INPUTS = 12;
        public static final int MAX_OUTPUTS = 18;
        public static final int MAX_UPGRADES = 3;
        public static final int MAX_LANES = 9;
        /** One input, one output, no upgrades. */
        public static final Layout SIMPLE = new Layout(1, 1, List.of());

        public Layout {
            if (inputs < 0 || outputs < 0 || lanes < 1 || lanes > MAX_LANES || sharedInputs < 0
                    || inputs * lanes + sharedInputs > MAX_INPUTS || outputs * lanes > MAX_OUTPUTS
                    || upgrades.size() > MAX_UPGRADES) {
                throw new IllegalArgumentException("bad machine layout: " + inputs + "/" + outputs + "/" + upgrades
                        + " x" + lanes + " +" + sharedInputs);
            }
            upgrades = List.copyOf(upgrades);
        }

        public Layout(int inputs, int outputs, List<UpgradeSlot> upgrades) {
            this(inputs, outputs, upgrades, 1, 0);
        }

        /** All input slots: every lane's and the shared ones. */
        public int inputSlots() {
            return inputs * lanes + sharedInputs;
        }

        /** All output slots. */
        public int outputSlots() {
            return outputs * lanes;
        }

        public boolean isFactory() {
            return lanes > 1;
        }

        /** Indices (into all input slots) of lane {@code lane}'s inputs, then the shared ones. */
        public int[] laneInputs(int lane) {
            int[] out = new int[inputs + sharedInputs];
            for (int i = 0; i < inputs; i++) {
                out[i] = lane * inputs + i;
            }
            for (int i = 0; i < sharedInputs; i++) {
                out[inputs + i] = lanes * inputs + i;
            }
            return out;
        }

        /** Indices (into all output slots) of lane {@code lane}'s outputs. */
        public int[] laneOutputs(int lane) {
            int[] out = new int[outputs];
            for (int i = 0; i < outputs; i++) {
                out[i] = lane * outputs + i;
            }
            return out;
        }

        public static final net.minecraft.network.codec.StreamCodec<io.netty.buffer.ByteBuf, Layout> STREAM_CODEC =
                net.minecraft.network.codec.StreamCodec.composite(
                        net.minecraft.network.codec.ByteBufCodecs.VAR_INT, Layout::inputs,
                        net.minecraft.network.codec.ByteBufCodecs.VAR_INT, Layout::outputs,
                        net.minecraft.network.codec.StreamCodec.composite(
                                net.minecraft.resources.ResourceLocation.STREAM_CODEC, UpgradeSlot::kind,
                                net.minecraft.network.codec.ByteBufCodecs.VAR_INT, UpgradeSlot::max,
                                net.minecraft.network.codec.ByteBufCodecs.BOOL, UpgradeSlot::tool,
                                UpgradeSlot::new).apply(net.minecraft.network.codec.ByteBufCodecs.list(MAX_UPGRADES)),
                        Layout::upgrades,
                        net.minecraft.network.codec.ByteBufCodecs.VAR_INT, Layout::lanes,
                        net.minecraft.network.codec.ByteBufCodecs.VAR_INT, Layout::sharedInputs,
                        Layout::new);

        public void write(net.minecraft.nbt.CompoundTag tag) {
            tag.putInt("inputs", inputs);
            tag.putInt("outputs", outputs);
            tag.putInt("lanes", lanes);
            tag.putInt("shared_inputs", sharedInputs);
            net.minecraft.nbt.ListTag list = new net.minecraft.nbt.ListTag();
            for (UpgradeSlot u : upgrades) {
                net.minecraft.nbt.CompoundTag t = new net.minecraft.nbt.CompoundTag();
                t.putString("kind", u.kind().toString());
                t.putInt("max", u.max());
                if (u.tool()) {
                    t.putBoolean("tool", true);
                }
                list.add(t);
            }
            tag.put("upgrades", list);
        }

        /** A saved layout; anything unreadable gives {@code fallback}. */
        public static Layout read(net.minecraft.nbt.CompoundTag tag, Layout fallback) {
            try {
                List<UpgradeSlot> ups = new java.util.ArrayList<>();
                net.minecraft.nbt.ListTag list = tag.getList("upgrades", net.minecraft.nbt.Tag.TAG_COMPOUND);
                for (int i = 0; i < list.size(); i++) {
                    net.minecraft.resources.ResourceLocation kind =
                            net.minecraft.resources.ResourceLocation.tryParse(list.getCompound(i).getString("kind"));
                    if (kind == null) {
                        return fallback;
                    }
                    ups.add(new UpgradeSlot(kind, list.getCompound(i).getInt("max"), list.getCompound(i).getBoolean("tool")));
                }
                int lanes = tag.contains("lanes") ? tag.getInt("lanes") : 1;
                return new Layout(tag.getInt("inputs"), tag.getInt("outputs"), ups, lanes, tag.getInt("shared_inputs"));
            } catch (IllegalArgumentException e) {
                return fallback;
            }
        }
    }

    /**
     * What the rack's upgrade slots hold (copies, in layout order) and the state the handler keeps
     * for them in the rack, such as a grinding ball's wear (DESIGN.md §7.7).
     */
    record Upgrades(List<ItemStack> slots, net.minecraft.nbt.CompoundTag state) {
        public static final Upgrades NONE = new Upgrades(List.of(), new net.minecraft.nbt.CompoundTag());

        public Upgrades {
            slots = slots.stream().map(ItemStack::copy).toList();
            state = state.copy();
        }

        /** The stack in upgrade slot {@code i}, or empty. */
        public ItemStack slot(int i) {
            return i < slots.size() ? slots.get(i) : ItemStack.EMPTY;
        }

        /** How many items are in the upgrade slot of {@code kind} in {@code layout}. */
        public int count(Layout layout, net.minecraft.resources.ResourceLocation kind) {
            for (int i = 0; i < layout.upgrades().size(); i++) {
                if (layout.upgrades().get(i).kind().equals(kind)) {
                    return slot(i).getCount();
                }
            }
            return 0;
        }
    }

    /**
     * An operation as the rack's upgrades change it, and how much its active energy draw per tick is
     * multiplied by.
     */
    record Upgraded(Operation op, double energyFactor) {
        public Upgraded {
            energyFactor = Double.isFinite(energyFactor) && energyFactor > 0 ? energyFactor : 1;
        }
    }

    /**
     * What a handler changes in the rack when operations finish: its upgrade slots (in layout order)
     * and its upgrade state. Main thread, in the same step as the operations' items.
     */
    record UpgradeUse(List<ItemStack> slots, net.minecraft.nbt.CompoundTag state) {
    }

    /** The machine's slots (DESIGN.md §7.6). */
    default Layout layout(ServerType type) {
        return Layout.SIMPLE;
    }

    /** Whether upgrade slot {@code slot} of this type's layout takes {@code stack}. */
    default boolean acceptsUpgrade(ServerType type, int slot, ItemStack stack) {
        return false;
    }

    /**
     * The operation as the rack's upgrades change it (DESIGN.md §7.7). {@code lent}: the operation is
     * a crafting job's, whose outputs are fixed, so only time, energy and chemical may change.
     */
    default Upgraded upgrade(ServerType type, Operation op, Upgrades upgrades, boolean lent) {
        return new Upgraded(op, 1);
    }

    /**
     * {@code ops} operations of {@code op} (as {@link #upgrade} gave it, not lent) finished: what the
     * upgrades become (a grinding ball wears down), or null for no change.
     */
    default UpgradeUse finished(ServerType type, Operation op, int ops, Upgrades upgrades) {
        return null;
    }

    /**
     * How many operations the rack's tools allow now (Phase 22): 0 stops the rack (own and lent
     * operations alike; status "needs tools"), and a batch is never longer. A tool counts for as many
     * operations as it has durability left (Unbreaking may make it last longer). Handlers without
     * tools allow any number.
     */
    default int toolOps(ServerType type, Upgrades upgrades) {
        return Integer.MAX_VALUE;
    }

    /**
     * {@code ops} operations ran, of the rack's own slots or lent to a crafting job: what the tools
     * become (each wears as the machine wears it), or null for no change. Main thread, in the same
     * step as the operations' items.
     */
    default UpgradeUse wear(ServerType type, int ops, Upgrades upgrades, ServerLevel level) {
        return null;
    }

    /** Operations {@code stack}, a damageable tool, has left before it breaks (any number if it cannot break). */
    static int toolLife(ItemStack stack) {
        if (stack.isEmpty()) {
            return 0;
        }
        if (!stack.isDamageableItem()) {
            return Integer.MAX_VALUE;
        }
        return Math.max(0, stack.getMaxDamage() - stack.getDamageValue());
    }

    /**
     * The operation for these input slots (in the rack's order), or empty.
     *
     * @param selected the output chosen in the rack screen (stonecutter), or null
     */
    Optional<Operation> resolve(ServerType type, List<ItemStack> inputs, Item selected, ServerLevel level);

    /** As {@link #resolve(ServerType, List, Item, ServerLevel)}, for handlers whose recipes take a chemical. */
    default Optional<Operation> resolve(ServerType type, List<ItemStack> inputs, Item selected, ServerLevel level,
                                        Chemicals chemicals) {
        return resolve(type, inputs, selected, level);
    }

    /**
     * As {@link #resolve(ServerType, List, Item, ServerLevel, Chemicals)}, for handlers whose recipes
     * take or give a fluid.
     */
    default Optional<Operation> resolve(ServerType type, List<ItemStack> inputs, Item selected, ServerLevel level,
                                        Chemicals chemicals, Fluids fluids) {
        return resolve(type, inputs, selected, level, chemicals);
    }

    /** Whether racks of this handler keep a fluid tank for recipes that take a fluid. */
    default boolean usesFluids() {
        return false;
    }

    /** Whether racks of this handler keep a chemical tank. */
    default boolean usesChemicals() {
        return false;
    }

    /**
     * The input slot {@code stack} should go to in a rack of this type when a Chain routes it there
     * ({@code -1}: any slot), or empty if such a rack cannot use it.
     */
    Optional<Integer> slotFor(ServerType type, ItemStack stack, Item selected, ServerLevel level);

    /** Outputs a player can choose between for these inputs (stonecutter); empty if there is no choice. */
    default List<ItemStack> choices(ServerType type, List<ItemStack> inputs, ServerLevel level) {
        return List.of();
    }

    /** Whether {@code "ticks_per_operation": "recipe"} works (the recipes have a duration). */
    boolean hasRecipeTime();

    /** Ticks per operation: the type's, or the recipe's when the type says "recipe". */
    static int duration(ServerType type, int recipeTime) {
        return type.ticksPerOperation() == ServerType.RECIPE_TIME ? recipeTime : type.ticksPerOperation();
    }
}
