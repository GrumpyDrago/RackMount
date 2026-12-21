package dev.rackmount.compat.enderio;

import com.enderio.core.common.recipes.OutputStack;
import com.enderio.enderio.content.machines.alloy.AlloySmeltingRecipe;
import com.enderio.enderio.content.machines.sag_mill.SagMillingRecipe;
import com.enderio.enderio.content.machines.slicer.SlicingRecipe;
import com.enderio.enderio.content.machines.vat.FermentingRecipe;
import com.enderio.enderio.api.capacitor.CapacitorData;
import com.enderio.enderio.api.capacitor.CapacitorModifier;
import com.enderio.enderio.api.components.GrindingBallData;
import com.enderio.enderio.init.EIODataComponents;
import dev.rackmount.data.ServerType;
import dev.rackmount.processing.MachineHandler;
import dev.rackmount.processing.MachineHandler.Layout;
import dev.rackmount.processing.MachineHandler.Operation;
import dev.rackmount.processing.MachineHandler.UpgradeSlot;
import dev.rackmount.processing.MachineHandler.Upgraded;
import dev.rackmount.processing.MachineHandlers;
import dev.rackmount.storage.FluidKey;
import dev.rackmount.storage.ItemKey;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.AxeItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ShearsItem;
import net.minecraft.world.item.Tiers;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.neoforged.neoforge.common.crafting.SizedIngredient;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.crafting.SizedFluidIngredient;

/**
 * Handlers for EnderIO's machines (DESIGN.md §7.3, §12). The SAG Mill and Alloy Smelter take the
 * server type's {@code ticks_per_operation} (EnderIO times them by energy, not ticks); the Vat can
 * use its recipes' own ticks. Capacitors and grinding balls work in their upgrade slots as in EnderIO
 * (DESIGN.md §7.7).
 */
final class EnderIOHandlers {

    static final ResourceLocation CAPACITOR = ResourceLocation.fromNamespaceAndPath("enderio", "capacitor");
    static final ResourceLocation GRINDING_BALL = ResourceLocation.fromNamespaceAndPath("enderio", "grinding_ball");
    /** The Slice'n'Splice's tool slots (Phase 22): tools, not upgrades, so any mod's axe or shears. */
    static final ResourceLocation AXE = ResourceLocation.fromNamespaceAndPath("enderio", "axe");
    static final ResourceLocation SHEARS = ResourceLocation.fromNamespaceAndPath("enderio", "shears");

    private EnderIOHandlers() {
    }

    /** Whether {@code stack} is a capacitor (it carries capacitor data). */
    static boolean isCapacitor(ItemStack stack) {
        return stack.has(EIODataComponents.CAPACITOR_DATA);
    }

    /**
     * The capacitor's energy use level: EnderIO machines draw their base energy per tick times its
     * square and finish a recipe's energy that much sooner. No capacitor works as a Basic one (1).
     */
    static float capacitorLevel(ItemStack stack) {
        CapacitorData data = stack.get(EIODataComponents.CAPACITOR_DATA);
        float level = data == null ? 1 : data.getModifier(CapacitorModifier.ENERGY_USE);
        return level > 0 && Float.isFinite(level) ? level : 1;
    }

    /** {@code op} at capacitor {@code level}: the same energy per operation, drawn level² faster. */
    static Upgraded withCapacitor(Operation op, float level, double timeFactor) {
        double square = (double) level * level;
        int duration = (int) Math.max(1, Math.min(Integer.MAX_VALUE, Math.round(op.duration() * timeFactor / square)));
        return new Upgraded(new Operation(op.token(), op.needs(), op.outputs(), duration, op.chemical(), op.chances(),
                op.fluid(), op.fluidOutputs()), square);
    }

    /** One capacitor slot (Alloy Smelter). */
    private static final Layout CAPACITOR_ONLY = new Layout(3, 1, List.of(new UpgradeSlot(CAPACITOR, 1)));

    /**
     * SAG Mill: one item in; outputs certain to come are outputs, the others chances. Four output
     * slots, a grinding ball slot and a capacitor slot, as the SAG Mill. A grinding ball works as in
     * EnderIO for recipes that use one: it multiplies the outputs and the chances, scales the energy
     * (and so the time), and wears down by the energy it is used for; the next ball is then taken
     * from the slot. A ball in use is kept in the rack's upgrade state.
     */
    static final class SagMilling implements MachineHandler {

        private static final Layout LAYOUT = new Layout(1, 4,
                List.of(new UpgradeSlot(GRINDING_BALL, 64), new UpgradeSlot(CAPACITOR, 1)));
        private static final int BALL = 0;
        private static final int CAP = 1;

        /** What {@link #upgrade} needs of a resolved recipe, by token (main thread only). */
        private record Info(int energy, SagMillingRecipe.BonusType bonus) {
        }

        private final Map<Long, Info> infos = new ConcurrentHashMap<>();

        @Override
        public Layout layout(ServerType type) {
            return LAYOUT;
        }

        @Override
        public boolean acceptsUpgrade(ServerType type, int slot, ItemStack stack) {
            return slot == BALL ? ballData(stack) != null : slot == CAP && isCapacitor(stack);
        }

        private static GrindingBallData ballData(ItemStack stack) {
            return stack.isEmpty() ? null : stack.getItemHolder().getData(GrindingBallData.DATA_MAP_TYPE);
        }

        /** The ball in use (upgrade state), else the one the next operation takes from the slot, else none. */
        private static GrindingBallData ball(Upgrades upgrades) {
            ResourceLocation inUse = ResourceLocation.tryParse(upgrades.state().getString("ball"));
            if (inUse != null && BuiltInRegistries.ITEM.containsKey(inUse)) {
                GrindingBallData data = ballData(new ItemStack(BuiltInRegistries.ITEM.get(inUse)));
                return data == null ? GrindingBallData.IDENTITY : data;
            }
            GrindingBallData data = ballData(upgrades.slot(BALL));
            return data == null ? GrindingBallData.IDENTITY : data;
        }

        @Override
        public Upgraded upgrade(ServerType type, Operation op, Upgrades upgrades, boolean lent) {
            Info info = infos.get(op.token());
            GrindingBallData ball = lent || info == null || !info.bonus().useGrindingBall()
                    ? GrindingBallData.IDENTITY : ball(upgrades);
            Upgraded u = withCapacitor(op, capacitorLevel(upgrades.slot(CAP)), ball.powerUse());
            if (ball.isIdentity()) {
                return u;
            }
            // As SagMillingRecipe.craft: whole passes always run, the fraction left runs by chance;
            // each pass rolls every output at its chance times the ball's bonus.
            float multiplier = info.bonus().canMultiply() ? ball.outputMultiplier() : 1;
            float bonus = info.bonus().doChance() ? ball.bonusMultiplier() : 1;
            int passes = (int) Math.floor(multiplier);
            double fraction = multiplier - passes;
            List<ItemStack> outputs = new ArrayList<>();
            List<Chance> chances = new ArrayList<>();
            List<Chance> each = new ArrayList<>();
            op.outputs().forEach(o -> each.add(new Chance(o, 1)));
            each.addAll(op.chances());
            for (Chance c : each) {
                double p = Math.min(1, c.chance() * bonus);
                for (int i = 0; i < passes; i++) {
                    if (p >= 1) {
                        outputs.add(c.stack());
                    } else if (p > 0) {
                        chances.add(new Chance(c.stack(), p));
                    }
                }
                if (fraction > 0 && p > 0) {
                    chances.add(new Chance(c.stack(), fraction * p));
                }
            }
            Operation o = u.op();
            return new Upgraded(new Operation(o.token(), o.needs(), outputs, o.duration(), o.chemical(), chances,
                    o.fluid(), o.fluidOutputs()), u.energyFactor());
        }

        @Override
        public UpgradeUse finished(ServerType type, Operation op, int ops, Upgrades upgrades) {
            Info info = infos.get(op.token());
            if (info == null || !info.bonus().useGrindingBall()) {
                return null;
            }
            List<ItemStack> slots = new ArrayList<>(upgrades.slots().stream().map(ItemStack::copy).toList());
            CompoundTag state = upgrades.state().copy();
            for (int i = 0; i < ops; i++) {
                if (!state.contains("ball")) {
                    // As the SAG Mill: an operation takes a fresh ball from the slot when none is in use.
                    ItemStack next = slots.size() > BALL ? slots.get(BALL) : ItemStack.EMPTY;
                    GrindingBallData data = ballData(next);
                    if (data == null || data.isIdentity()) {
                        break;
                    }
                    state.putString("ball", BuiltInRegistries.ITEM.getKey(next.getItem()).toString());
                    state.putInt("damage", 0);
                    next.shrink(1);
                }
                GrindingBallData data = ball(new Upgrades(slots, state));
                int damage = state.getInt("damage") + (int) (info.energy() * data.powerUse());
                if (damage >= data.durability()) {
                    state.remove("ball");
                    state.remove("damage");
                } else {
                    state.putInt("damage", damage);
                }
            }
            return new UpgradeUse(slots, state);
        }

        @Override
        public Optional<Operation> resolve(ServerType type, List<ItemStack> inputs, Item selected, ServerLevel level) {
            List<RecipeHolder<?>> recipes = MachineHandlers.recipes(type, SagMillingRecipe.class, level);
            for (ItemStack stack : inputs) {
                if (stack.isEmpty()) {
                    continue;
                }
                for (RecipeHolder<?> h : recipes) {
                    SagMillingRecipe r = (SagMillingRecipe) h.value();
                    if (!r.input().test(stack)) {
                        continue;
                    }
                    List<ItemStack> outputs = new ArrayList<>();
                    List<Chance> chances = new ArrayList<>();
                    for (SagMillingRecipe.OutputItem out : r.outputs()) {
                        if (!out.isPresent()) {
                            continue; // an optional output whose tag is empty
                        }
                        ItemStack item = out.getItemStack();
                        if (item.isEmpty() || out.chance() <= 0) {
                            continue;
                        }
                        if (out.chance() >= 1) {
                            outputs.add(item);
                        } else {
                            chances.add(new Chance(item, out.chance()));
                        }
                    }
                    if (outputs.isEmpty() && chances.isEmpty()) {
                        continue;
                    }
                    List<Need> needs = List.of(new Need(ItemKey.of(stack), 1));
                    long token = MachineHandlers.token(h, needs);
                    infos.put(token, new Info(r.energy(), r.bonusType()));
                    return Optional.of(new Operation(token, needs, outputs, type.ticksPerOperation(), null, chances));
                }
            }
            return Optional.empty();
        }

        @Override
        public Optional<Integer> slotFor(ServerType type, ItemStack stack, Item selected, ServerLevel level) {
            for (RecipeHolder<?> h : MachineHandlers.recipes(type, SagMillingRecipe.class, level)) {
                if (((SagMillingRecipe) h.value()).input().test(stack)) {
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
     * Alloy Smelter: up to three sized inputs, each from its own input slot, one item out. Recipes
     * with more inputs come first, so iron, coal and obsidian make Dark Steel rather than a recipe
     * that would use two of them. The furnace recipes EnderIO adds to the type are left out: a
     * furnace Machine Server does those.
     */
    static final class AlloySmelting implements MachineHandler {

        @Override
        public Layout layout(ServerType type) {
            return CAPACITOR_ONLY;
        }

        @Override
        public boolean acceptsUpgrade(ServerType type, int slot, ItemStack stack) {
            return slot == 0 && isCapacitor(stack);
        }

        @Override
        public Upgraded upgrade(ServerType type, Operation op, Upgrades upgrades, boolean lent) {
            return withCapacitor(op, capacitorLevel(upgrades.slot(0)), 1);
        }

        @Override
        public Optional<Operation> resolve(ServerType type, List<ItemStack> inputs, Item selected, ServerLevel level) {
            List<RecipeHolder<?>> recipes = new ArrayList<>(alloys(type, level));
            recipes.sort(Comparator.comparingInt((RecipeHolder<?> h) -> -((AlloySmeltingRecipe) h.value()).inputs().size()));
            for (RecipeHolder<?> h : recipes) {
                AlloySmeltingRecipe r = (AlloySmeltingRecipe) h.value();
                int[] slots = assign(r.inputs(), inputs);
                if (slots == null) {
                    continue;
                }
                ItemStack out = r.output().copy();
                if (out.isEmpty()) {
                    continue;
                }
                List<Need> needs = new ArrayList<>();
                for (int i = 0; i < slots.length; i++) {
                    needs.add(new Need(ItemKey.of(inputs.get(slots[i])), r.inputs().get(i).count()));
                }
                return Optional.of(new Operation(MachineHandlers.token(h, needs), needs, List.of(out), type.ticksPerOperation()));
            }
            return Optional.empty();
        }

        /** A distinct input slot for each ingredient (by type; counts are waited for), or null. */
        private static int[] assign(List<SizedIngredient> ingredients, List<ItemStack> inputs) {
            int[] slots = new int[ingredients.size()];
            return assign(ingredients, inputs, slots, 0, new boolean[inputs.size()]) ? slots : null;
        }

        private static boolean assign(List<SizedIngredient> ingredients, List<ItemStack> inputs, int[] slots, int at,
                                      boolean[] used) {
            if (at == ingredients.size()) {
                return true;
            }
            for (int s = 0; s < inputs.size(); s++) {
                if (!used[s] && !inputs.get(s).isEmpty() && ingredients.get(at).ingredient().test(inputs.get(s))) {
                    used[s] = true;
                    slots[at] = s;
                    if (assign(ingredients, inputs, slots, at + 1, used)) {
                        return true;
                    }
                    used[s] = false;
                }
            }
            return false;
        }

        private static List<RecipeHolder<?>> alloys(ServerType type, ServerLevel level) {
            return MachineHandlers.recipes(type, AlloySmeltingRecipe.class, level).stream()
                    .filter(h -> !((AlloySmeltingRecipe) h.value()).isSmelting()).toList();
        }

        @Override
        public Optional<Integer> slotFor(ServerType type, ItemStack stack, Item selected, ServerLevel level) {
            for (RecipeHolder<?> h : alloys(type, level)) {
                for (SizedIngredient in : ((AlloySmeltingRecipe) h.value()).inputs()) {
                    if (in.ingredient().test(stack)) {
                        return Optional.of(-1);
                    }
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
     * Vat: a fluid from the rack's fluid tank and one of each of two reagents (two input slots, either
     * order) in, a fluid out into the fluid output tank. How much comes out depends on the reagents,
     * as EnderIO's recipe works it out. The tank's fluid is used first; fluids the network lacked
     * lately come last.
     */
    static final class Fermenting implements MachineHandler {

        /** Two reagent slots; what it makes is a fluid. The Vat takes no capacitor. */
        private static final Layout LAYOUT = new Layout(2, 0, List.of());

        @Override
        public Layout layout(ServerType type) {
            return LAYOUT;
        }

        @Override
        public Optional<Operation> resolve(ServerType type, List<ItemStack> inputs, Item selected, ServerLevel level) {
            return resolve(type, inputs, selected, level, Chemicals.NONE, Fluids.NONE);
        }

        @Override
        public Optional<Operation> resolve(ServerType type, List<ItemStack> inputs, Item selected, ServerLevel level,
                                           Chemicals chemicals, Fluids fluids) {
            List<RecipeHolder<?>> recipes = MachineHandlers.recipes(type, FermentingRecipe.class, level);
            for (int i = 0; i < inputs.size(); i++) {
                for (int j = i + 1; j < inputs.size(); j++) {
                    ItemStack left = inputs.get(i);
                    ItemStack right = inputs.get(j);
                    if (left.isEmpty() || right.isEmpty()) {
                        continue;
                    }
                    for (RecipeHolder<?> h : recipes) {
                        FermentingRecipe r = (FermentingRecipe) h.value();
                        FluidStack fluid = pick(r.input(), fluids);
                        if (fluid == null) {
                            continue;
                        }
                        FermentingRecipe.Input in = new FermentingRecipe.Input(left.copyWithCount(1), right.copyWithCount(1), fluid);
                        if (!r.matches(in, level)) {
                            continue;
                        }
                        FluidStack out = r.craft(in, level.registryAccess()).stream().filter(OutputStack::isFluid)
                                .map(OutputStack::getFluid).filter(f -> !f.isEmpty()).findFirst().orElse(FluidStack.EMPTY);
                        if (out.isEmpty()) {
                            continue;
                        }
                        List<Need> needs = List.of(new Need(ItemKey.of(left), 1), new Need(ItemKey.of(right), 1));
                        FluidAmount take = new FluidAmount(FluidKey.of(fluid), fluid.getAmount());
                        FluidAmount give = new FluidAmount(FluidKey.of(out), out.getAmount());
                        long token = (MachineHandlers.token(h, needs) * 31 + take.hashCode()) * 31 + give.amount();
                        return Optional.of(new Operation(token, needs, List.of(), MachineHandler.duration(type, r.ticks()),
                                null, List.of(), take, List.of(give)));
                    }
                }
            }
            return Optional.empty();
        }

        /** The tank's fluid if the recipe takes it, else the first one the network has not lacked lately. */
        private static FluidStack pick(SizedFluidIngredient ingredient, Fluids fluids) {
            if (fluids.inTank() != null) {
                FluidStack tank = fluids.inTank().toStack(ingredient.amount());
                if (ingredient.test(tank)) {
                    return tank;
                }
            }
            for (FluidStack f : ingredient.getFluids()) {
                if (!f.isEmpty() && !fluids.missing().contains(FluidKey.of(f))) {
                    return f.copyWithAmount(ingredient.amount());
                }
            }
            return null;
        }

        @Override
        public Optional<Integer> slotFor(ServerType type, ItemStack stack, Item selected, ServerLevel level) {
            for (RecipeHolder<?> h : MachineHandlers.recipes(type, FermentingRecipe.class, level)) {
                FermentingRecipe r = (FermentingRecipe) h.value();
                if (stack.is(r.firstReagent()) || stack.is(r.secondReagent())) {
                    return Optional.of(-1);
                }
            }
            return Optional.empty();
        }

        @Override
        public boolean usesFluids() {
            return true;
        }

        @Override
        public boolean hasRecipeTime() {
            return true;
        }
    }

    /**
     * Slice'n'Splice (Phase 22): six input slots, each recipe input from its own slot (slot i for
     * input i, as EnderIO matches them), one item out. A capacitor slot, and an axe and a shears slot
     * that are part of the machine as in EnderIO: it runs only with both, any mod's (an axe better
     * than wood, as the Slice'n'Splice takes), and each operation wears both by one (Unbreaking
     * applies) until they break, also when the rack is lent to a crafting job.
     */
    static final class Slicing implements MachineHandler {

        private static final Layout LAYOUT = new Layout(6, 1, List.of(new UpgradeSlot(CAPACITOR, 1),
                new UpgradeSlot(AXE, 1, true), new UpgradeSlot(SHEARS, 1, true)));
        private static final int CAP = 0;
        private static final int AXE_SLOT = 1;
        private static final int SHEARS_SLOT = 2;

        @Override
        public Layout layout(ServerType type) {
            return LAYOUT;
        }

        @Override
        public boolean acceptsUpgrade(ServerType type, int slot, ItemStack stack) {
            return switch (slot) {
                case CAP -> isCapacitor(stack);
                case AXE_SLOT -> isAxe(stack);
                case SHEARS_SLOT -> stack.getItem() instanceof ShearsItem;
                default -> false;
            };
        }

        /** As the Slice'n'Splice's axe slot: any axe but a wooden one. */
        static boolean isAxe(ItemStack stack) {
            return stack.getItem() instanceof AxeItem axe && axe.getTier() != Tiers.WOOD;
        }

        @Override
        public Upgraded upgrade(ServerType type, Operation op, Upgrades upgrades, boolean lent) {
            return withCapacitor(op, capacitorLevel(upgrades.slot(CAP)), 1);
        }

        @Override
        public int toolOps(ServerType type, Upgrades upgrades) {
            return Math.min(MachineHandler.toolLife(upgrades.slot(AXE_SLOT)), MachineHandler.toolLife(upgrades.slot(SHEARS_SLOT)));
        }

        @Override
        public UpgradeUse wear(ServerType type, int ops, Upgrades upgrades, ServerLevel level) {
            List<ItemStack> slots = new ArrayList<>(upgrades.slots().stream().map(ItemStack::copy).toList());
            if (slots.size() <= SHEARS_SLOT) {
                return null;
            }
            for (int i = 0; i < ops; i++) {
                // As SlicerBlockEntity.consumeInputs: one point each, Unbreaking applies, a broken tool is gone.
                slots.get(AXE_SLOT).hurtAndBreak(1, level, null, item -> {
                });
                slots.get(SHEARS_SLOT).hurtAndBreak(1, level, null, item -> {
                });
            }
            return new UpgradeUse(slots, upgrades.state());
        }

        @Override
        public Optional<Operation> resolve(ServerType type, List<ItemStack> inputs, Item selected, ServerLevel level) {
            // Six places; a pattern's inputs may come shorter, or longer with nothing past the sixth.
            if (inputs.stream().allMatch(ItemStack::isEmpty) || inputs.stream().skip(6).anyMatch(s -> !s.isEmpty())) {
                return Optional.empty();
            }
            List<ItemStack> one = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                one.add(i < inputs.size() ? inputs.get(i).copyWithCount(Math.min(1, inputs.get(i).getCount())) : ItemStack.EMPTY);
            }
            SlicingRecipe.Input input = new SlicingRecipe.Input(one);
            for (RecipeHolder<?> h : MachineHandlers.recipes(type, SlicingRecipe.class, level)) {
                SlicingRecipe r = (SlicingRecipe) h.value();
                if (r.inputs().size() > one.size() || !r.matches(input, level)) {
                    continue;
                }
                ItemStack out = r.output().copy();
                if (out.isEmpty()) {
                    continue;
                }
                List<Need> needs = new ArrayList<>();
                for (int i = 0; i < r.inputs().size(); i++) {
                    if (!one.get(i).isEmpty()) {
                        needs.add(new Need(ItemKey.of(one.get(i)), 1, i)); // one from each recipe slot
                    }
                }
                if (needs.isEmpty()) {
                    continue;
                }
                return Optional.of(new Operation(MachineHandlers.token(h, needs), needs, List.of(out), type.ticksPerOperation()));
            }
            return Optional.empty();
        }

        @Override
        public Optional<Integer> slotFor(ServerType type, ItemStack stack, Item selected, ServerLevel level) {
            return Optional.empty(); // never fed by a Chain: each input has its own place, as the Assembler's grid
        }

        @Override
        public boolean hasRecipeTime() {
            return false;
        }
    }
}
