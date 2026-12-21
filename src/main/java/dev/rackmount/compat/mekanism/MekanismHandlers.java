package dev.rackmount.compat.mekanism;

import dev.rackmount.data.ServerType;
import dev.rackmount.processing.MachineHandler;
import dev.rackmount.processing.MachineHandlers;
import dev.rackmount.storage.ChemicalKey;
import dev.rackmount.storage.ItemKey;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import mekanism.api.Upgrade;
import mekanism.api.chemical.Chemical;
import mekanism.api.chemical.ChemicalStack;
import mekanism.api.recipes.CombinerRecipe;
import mekanism.api.recipes.ItemStackChemicalToItemStackRecipe;
import mekanism.api.recipes.ItemStackToItemStackRecipe;
import mekanism.api.recipes.SawmillRecipe;
import mekanism.api.recipes.ingredients.ChemicalStackIngredient;
import mekanism.common.block.attribute.Attribute;
import mekanism.common.block.attribute.AttributeFactoryType;
import mekanism.common.block.attribute.AttributeUpgradeSupport;
import mekanism.common.config.MekanismConfig;
import mekanism.common.item.interfaces.IUpgradeItem;
import mekanism.common.tier.FactoryTier;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.BlockItem;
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

    /** Upgrades that change what a rack does (Muffling, Anchor and the like have nothing to act on). */
    private static final List<Upgrade> USEFUL = List.of(Upgrade.SPEED, Upgrade.ENERGY, Upgrade.CHEMICAL);

    /** The upgrade slot kind of {@code upgrade}: {@code mekanism:speed} and so on. */
    static ResourceLocation kind(Upgrade upgrade) {
        return ResourceLocation.fromNamespaceAndPath("mekanism", upgrade.getSerializedName());
    }

    /**
     * A Mekanism machine's slots (DESIGN.md §7.6, §7.7): its item inputs and outputs, and one slot
     * for each upgrade it supports that matters here (Speed, Energy, Chemical), taking as many as
     * Mekanism allows. Upgrades scale as in Mekanism, by its {@code maxUpgradeMultiplier} config;
     * the Energy upgrade only lowers energy use: racks have no buffer for it to grow (all power
     * comes from the Controller).
     */
    abstract static class Upgradable implements MachineHandler {
        private final int inputs;
        private final int outputs;
        /** Of the machine's inputs, those a factory shares between its lanes (the Combiner's extra slot). */
        private final int shared;

        Upgradable(int inputs, int outputs) {
            this(inputs, outputs, 0);
        }

        Upgradable(int inputs, int outputs, int shared) {
            this.inputs = inputs;
            this.outputs = outputs;
            this.shared = shared;
        }

        /**
         * The simulated machine's lanes (DESIGN.md §7.8): a factory block's tier processes (3, 5, 7,
         * 9), else 1.
         */
        static int lanes(ServerType type) {
            Item item = BuiltInRegistries.ITEM.get(type.machineItem());
            if (!(item instanceof BlockItem blockItem) || Attribute.get(blockItem.getBlock(), AttributeFactoryType.class) == null) {
                return 1;
            }
            FactoryTier tier = Attribute.getTier(blockItem.getBlock(), FactoryTier.class);
            return tier == null ? 1 : Math.min(Layout.MAX_LANES, tier.processes);
        }

        /** The useful upgrades the simulated machine supports, in slot order. */
        static List<Upgrade> supported(ServerType type) {
            Item item = BuiltInRegistries.ITEM.get(type.machineItem());
            if (!(item instanceof BlockItem blockItem)) {
                return List.of();
            }
            AttributeUpgradeSupport support = Attribute.get(blockItem.getBlock(), AttributeUpgradeSupport.class);
            if (support == null) {
                return List.of();
            }
            return USEFUL.stream().filter(support.supportedUpgrades()::contains).toList();
        }

        @Override
        public Layout layout(ServerType type) {
            List<UpgradeSlot> upgrades = supported(type).stream().map(u -> new UpgradeSlot(kind(u), u.getMax())).toList();
            int lanes = lanes(type);
            if (lanes == 1) {
                return new Layout(inputs, outputs, upgrades);
            }
            return new Layout(inputs - shared, outputs, upgrades, lanes, shared);
        }

        @Override
        public boolean acceptsUpgrade(ServerType type, int slot, ItemStack stack) {
            List<Upgrade> supported = supported(type);
            return slot >= 0 && slot < supported.size() && stack.getItem() instanceof IUpgradeItem item
                    && item.getUpgradeType(stack) == supported.get(slot);
        }

        @Override
        public Upgraded upgrade(ServerType type, Operation op, Upgrades upgrades, boolean lent) {
            List<Upgrade> supported = supported(type);
            Layout layout = layout(type);
            double speed = fraction(upgrades, layout, Upgrade.SPEED);
            double energy = fraction(upgrades, layout, Upgrade.ENERGY);
            double chemical = fraction(upgrades, layout, Upgrade.CHEMICAL);
            if (speed == 0 && energy == 0 && chemical == 0) {
                return new Upgraded(op, 1);
            }
            double m = MekanismConfig.general.maxUpgradeMultiplier.get();
            // As MekanismUtils.getTicks, getEnergyPerTick and getBaseUsage.
            int duration = (int) Math.max(1, Math.min(Integer.MAX_VALUE, op.duration() * Math.pow(m, -speed)));
            double energyFactor = Math.pow(m, 2 * speed - energy);
            ChemicalNeed need = op.chemical();
            if (need != null && need.perTick() && supported.contains(Upgrade.CHEMICAL)) {
                need = new ChemicalNeed(need.key(), Math.round(need.amount() * Math.pow(m, speed - chemical)), true);
            }
            return new Upgraded(new Operation(op.token(), op.needs(), op.outputs(), duration, need, op.chances(),
                    op.fluid(), op.fluidOutputs()), energyFactor);
        }

        /** Installed upgrades of {@code upgrade} as a fraction of Mekanism's maximum. */
        private static double fraction(Upgrades upgrades, Layout layout, Upgrade upgrade) {
            int n = Math.min(upgrades.count(layout, kind(upgrade)), upgrade.getMax());
            return (double) n / upgrade.getMax();
        }
    }

    /** Enriching, crushing, smelting: one item in, one item out. */
    static final class ItemToItem extends Upgradable {

        ItemToItem() {
            super(1, 1);
        }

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
    static final class ItemChemicalToItem extends Upgradable {

        ItemChemicalToItem() {
            super(1, 1);
        }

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
                            new ChemicalNeed(key, perOp, r.perTickUsage()), List.of()));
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
    static final class Combining extends Upgradable {

        /** Main input and extra input, as the Combiner's two slots. */
        Combining() {
            super(2, 1, 1); // a Combining Factory's lanes share one extra slot
        }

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
    static final class Sawing extends Upgradable {

        /** Main output and byproduct, as the Sawmill's two output slots. */
        Sawing() {
            super(1, 2);
        }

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
