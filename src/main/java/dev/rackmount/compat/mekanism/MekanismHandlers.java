package dev.rackmount.compat.mekanism;

import dev.rackmount.data.ServerType;
import dev.rackmount.processing.MachineHandler;
import dev.rackmount.processing.MachineHandlers;
import dev.rackmount.storage.ChemicalKey;
import dev.rackmount.storage.ItemKey;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import mekanism.api.chemical.Chemical;
import mekanism.api.chemical.ChemicalStack;
import mekanism.api.recipes.CombinerRecipe;
import mekanism.api.recipes.ItemStackChemicalToItemStackRecipe;
import mekanism.api.recipes.ItemStackToItemStackRecipe;
import mekanism.api.recipes.SawmillRecipe;
import mekanism.api.recipes.ingredients.ChemicalStackIngredient;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeHolder;

/**
 * Handlers for Mekanism's machines (DESIGN.md §7.3, §12). Operations take the server type's
 * {@code ticks_per_operation} (Mekanism machines have no per-recipe time); a chemical used per tick
 * costs its per-tick amount times those ticks, as in Mekanism.
 */
final class MekanismHandlers {

    private MekanismHandlers() {
    }

    private static int count(long needed) {
        return (int) Math.max(1, Math.min(Integer.MAX_VALUE, needed));
    }

    /** Enriching, crushing, smelting: one item in, one item out. */
    static final class ItemToItem implements MachineHandler {

        @Override
        public Optional<Operation> resolve(ServerType type, List<ItemStack> inputs, Item selected, ServerLevel level) {
            List<RecipeHolder<?>> recipes = MachineHandlers.recipes(type, ItemStackToItemStackRecipe.class, level);
            for (ItemStack stack : inputs) {
                if (stack.isEmpty()) {
                    continue;
                }
                for (RecipeHolder<?> h : recipes) {
                    ItemStackToItemStackRecipe r = (ItemStackToItemStackRecipe) h.value();
                    if (!r.test(stack)) {
                        continue;
                    }
                    ItemStack out = r.getOutput(stack);
                    if (out.isEmpty()) {
                        continue;
                    }
                    List<Need> needs = List.of(new Need(ItemKey.of(stack), count(r.getInput().getNeededAmount(stack))));
                    return Optional.of(new Operation(MachineHandlers.token(h, needs), needs, List.of(out),
                            type.ticksPerOperation()));
                }
            }
            return Optional.empty();
        }

        @Override
        public Optional<Integer> slotFor(ServerType type, ItemStack stack, Item selected, ServerLevel level) {
            for (RecipeHolder<?> h : MachineHandlers.recipes(type, ItemStackToItemStackRecipe.class, level)) {
                if (((ItemStackToItemStackRecipe) h.value()).getInput().testType(stack)) {
                    return Optional.of(-1);
                }
            }
            return Optional.empty();
        }

        @Override
        public boolean hasRecipeTime() {
            return false;
        }
    }

    /**
     * Compressing, purifying, injecting, infusing: an item and a chemical in, an item out. The
     * chemical comes from the rack's tank; recipes using what the tank holds come first, and those
     * whose chemical the network lacks last.
     */
    static final class ItemChemicalToItem implements MachineHandler {

        @Override
        public Optional<Operation> resolve(ServerType type, List<ItemStack> inputs, Item selected, ServerLevel level) {
            return resolve(type, inputs, selected, level, Chemicals.NONE);
        }

        @Override
        public Optional<Operation> resolve(ServerType type, List<ItemStack> inputs, Item selected, ServerLevel level,
                                           Chemicals chemicals) {
            List<RecipeHolder<?>> recipes = MachineHandlers.recipes(type, ItemStackChemicalToItemStackRecipe.class, level);
            for (ItemStack stack : inputs) {
                if (stack.isEmpty()) {
                    continue;
                }
                for (RecipeHolder<?> h : recipes) {
                    ItemStackChemicalToItemStackRecipe r = (ItemStackChemicalToItemStackRecipe) h.value();
                    if (!r.getItemInput().test(stack)) {
                        continue;
                    }
                    ChemicalStackIngredient ingredient = r.getChemicalInput();
                    Holder<Chemical> chemical = pick(ingredient, chemicals);
                    if (chemical == null) {
                        continue;
                    }
                    ChemicalStack given = new ChemicalStack(chemical, ingredient.amount());
                    if (!r.test(stack, given)) {
                        continue;
                    }
                    ItemStack out = r.getOutput(stack, given);
                    if (out.isEmpty()) {
                        continue;
                    }
                    ChemicalKey key = MekanismChemicalBridge.key(chemical.value());
                    long perOp = r.perTickUsage() ? ingredient.amount() * type.ticksPerOperation() : ingredient.amount();
                    List<Need> needs = List.of(new Need(ItemKey.of(stack), count(r.getItemInput().getNeededAmount(stack))));
                    long token = MachineHandlers.token(h, needs) * 31 + key.hashCode();
                    return Optional.of(new Operation(token, needs, List.of(out), type.ticksPerOperation(),
                            new ChemicalNeed(key, perOp), List.of()));
                }
            }
            return Optional.empty();
        }

        /** The tank's chemical if the recipe takes it, else the first one the network has not lacked lately. */
        private static Holder<Chemical> pick(ChemicalStackIngredient ingredient, Chemicals chemicals) {
            if (chemicals.inTank() != null) {
                Optional<Holder<Chemical>> tank = MekanismChemicalBridge.holder(chemicals.inTank());
                if (tank.isPresent() && ingredient.testType(tank.get())) {
                    return tank.get();
                }
            }
            for (ChemicalStack rep : ingredient.getRepresentations()) {
                if (!rep.isEmpty() && !chemicals.missing().contains(MekanismChemicalBridge.key(rep.getChemical()))) {
                    return rep.getChemicalHolder();
                }
            }
            return null;
        }

        @Override
        public Optional<Integer> slotFor(ServerType type, ItemStack stack, Item selected, ServerLevel level) {
            for (RecipeHolder<?> h : MachineHandlers.recipes(type, ItemStackChemicalToItemStackRecipe.class, level)) {
                if (((ItemStackChemicalToItemStackRecipe) h.value()).getItemInput().testType(stack)) {
                    return Optional.of(-1);
                }
            }
            return Optional.empty();
        }

        @Override
        public boolean usesChemicals() {
            return true;
        }

        @Override
        public boolean hasRecipeTime() {
            return false;
        }
    }

    /** Combiner: a main and an extra item (from two different input slots) in, one item out. */
    static final class Combining implements MachineHandler {

        @Override
        public Optional<Operation> resolve(ServerType type, List<ItemStack> inputs, Item selected, ServerLevel level) {
            List<RecipeHolder<?>> recipes = MachineHandlers.recipes(type, CombinerRecipe.class, level);
            for (int i = 0; i < inputs.size(); i++) {
                for (int j = 0; j < inputs.size(); j++) {
                    ItemStack main = inputs.get(i);
                    ItemStack extra = inputs.get(j);
                    if (i == j || main.isEmpty() || extra.isEmpty()) {
                        continue;
                    }
                    for (RecipeHolder<?> h : recipes) {
                        CombinerRecipe r = (CombinerRecipe) h.value();
                        if (!r.test(main, extra)) {
                            continue;
                        }
                        ItemStack out = r.getOutput(main, extra);
                        if (out.isEmpty()) {
                            continue;
                        }
                        List<Need> needs = List.of(new Need(ItemKey.of(main), count(r.getMainInput().getNeededAmount(main))),
                                new Need(ItemKey.of(extra), count(r.getExtraInput().getNeededAmount(extra))));
                        return Optional.of(new Operation(MachineHandlers.token(h, needs), needs, List.of(out),
                                type.ticksPerOperation()));
                    }
                }
            }
            return Optional.empty();
        }

        @Override
        public Optional<Integer> slotFor(ServerType type, ItemStack stack, Item selected, ServerLevel level) {
            for (RecipeHolder<?> h : MachineHandlers.recipes(type, CombinerRecipe.class, level)) {
                CombinerRecipe r = (CombinerRecipe) h.value();
                if (r.getMainInput().testType(stack) || r.getExtraInput().testType(stack)) {
                    return Optional.of(-1);
                }
            }
            return Optional.empty();
        }

        @Override
        public boolean hasRecipeTime() {
            return false;
        }
    }

    /** Precision Sawmill: one item in, a main output and a byproduct given by chance. */
    static final class Sawing implements MachineHandler {

        @Override
        public Optional<Operation> resolve(ServerType type, List<ItemStack> inputs, Item selected, ServerLevel level) {
            List<RecipeHolder<?>> recipes = MachineHandlers.recipes(type, SawmillRecipe.class, level);
            for (ItemStack stack : inputs) {
                if (stack.isEmpty()) {
                    continue;
                }
                for (RecipeHolder<?> h : recipes) {
                    SawmillRecipe r = (SawmillRecipe) h.value();
                    if (!r.test(stack)) {
                        continue;
                    }
                    SawmillRecipe.ChanceOutput output = r.getOutput(stack);
                    ItemStack main = output.getMainOutput();
                    ItemStack secondary = output.getMaxSecondaryOutput();
                    if (main.isEmpty() && secondary.isEmpty()) {
                        continue;
                    }
                    List<Need> needs = List.of(new Need(ItemKey.of(stack), count(r.getInput().getNeededAmount(stack))));
                    List<ItemStack> outputs = main.isEmpty() ? List.of() : List.of(main);
                    List<Chance> chances = new ArrayList<>();
                    if (!secondary.isEmpty()) {
                        chances.add(new Chance(secondary, r.getSecondaryChance()));
                    }
                    return Optional.of(new Operation(MachineHandlers.token(h, needs), needs, outputs,
                            type.ticksPerOperation(), null, chances));
                }
            }
            return Optional.empty();
        }

        @Override
        public Optional<Integer> slotFor(ServerType type, ItemStack stack, Item selected, ServerLevel level) {
            for (RecipeHolder<?> h : MachineHandlers.recipes(type, SawmillRecipe.class, level)) {
                if (((SawmillRecipe) h.value()).getInput().testType(stack)) {
                    return Optional.of(-1);
                }
            }
            return Optional.empty();
        }

        @Override
        public boolean hasRecipeTime() {
            return false;
        }
    }
}
