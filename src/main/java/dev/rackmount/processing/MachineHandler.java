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

    /** One input the operation takes: {@code count} of exactly {@code key}. */
    record Need(ItemKey key, int count) {
    }

    /** The chemical one operation takes from the rack's tank (mB, DESIGN.md §12). */
    record ChemicalNeed(ChemicalKey key, long amount) {
        public ChemicalNeed {
            amount = Math.max(1, amount);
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
