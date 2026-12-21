package dev.rackmount.processing;

import dev.rackmount.Rackmount;
import dev.rackmount.data.ServerType;
import dev.rackmount.storage.ItemKey;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.item.crafting.SmithingRecipe;
import net.minecraft.world.item.crafting.SmithingRecipeInput;
import net.minecraft.world.item.crafting.StonecutterRecipe;

/**
 * The built-in handlers (DESIGN.md §7.3). {@code rackmount:crafting} (the Assembler) runs crafting
 * patterns for autocrafting jobs only (DESIGN.md §9.1): its input is a 3x3 grid, which a Machine
 * Rack's own three input slots cannot hold.
 */
public final class MachineHandlers {

    public static final ResourceLocation COOKING = id("cooking");
    public static final ResourceLocation STONECUTTING = id("stonecutting");
    public static final ResourceLocation SMITHING = id("smithing");
    public static final ResourceLocation CRAFTING = id("crafting");

    private static final Map<ResourceLocation, MachineHandler> HANDLERS = new java.util.concurrent.ConcurrentHashMap<>(Map.of(
            COOKING, new Cooking(),
            STONECUTTING, new Stonecutting(),
            SMITHING, new Smithing(),
            CRAFTING, new Crafting()));

    private MachineHandlers() {
    }

    public static Optional<MachineHandler> get(ResourceLocation id) {
        return Optional.ofNullable(HANDLERS.get(id));
    }

    /** Adds a handler (compat code, at mod construction: before any server type loads). */
    public static void register(ResourceLocation id, MachineHandler handler) {
        if (HANDLERS.putIfAbsent(id, handler) != null) {
            throw new IllegalStateException("Machine handler " + id + " is already registered");
        }
    }

    private static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath(Rackmount.MOD_ID, path);
    }

    /** Recipes of the type's recipe types that are {@code cls}, in recipe-manager order. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static <R> List<RecipeHolder<?>> recipes(ServerType type, Class<R> cls, ServerLevel level) {
        List<RecipeHolder<?>> out = new ArrayList<>();
        for (ResourceLocation id : type.recipeTypes()) {
            RecipeType<?> recipeType = BuiltInRegistries.RECIPE_TYPE.get(id);
            if (recipeType == null) {
                continue;
            }
            for (RecipeHolder<?> h : (List<RecipeHolder<?>>) (List) level.getRecipeManager().getAllRecipesFor((RecipeType) recipeType)) {
                if (cls.isInstance(h.value())) {
                    out.add(h);
                }
            }
        }
        return out;
    }

    public static long token(RecipeHolder<?> recipe, List<MachineHandler.Need> needs) {
        return (long) recipe.id().hashCode() * 1_000_003L + needs.hashCode();
    }

    /** Smelting, blasting, smoking, campfire: each input slot on its own, the first that cooks. */
    static final class Cooking implements MachineHandler {

        @Override
        public Optional<Operation> resolve(ServerType type, List<ItemStack> inputs, Item selected, ServerLevel level) {
            List<RecipeHolder<?>> recipes = recipes(type, AbstractCookingRecipe.class, level);
            for (ItemStack stack : inputs) {
                if (stack.isEmpty()) {
                    continue;
                }
                SingleRecipeInput input = new SingleRecipeInput(stack);
                for (RecipeHolder<?> h : recipes) {
                    AbstractCookingRecipe recipe = (AbstractCookingRecipe) h.value();
                    if (recipe.matches(input, level)) {
                        ItemStack result = recipe.assemble(input, level.registryAccess());
                        if (result.isEmpty()) {
                            continue;
                        }
                        List<Need> needs = List.of(new Need(ItemKey.of(stack), 1));
                        return Optional.of(new Operation(token(h, needs), needs, List.of(result),
                                MachineHandler.duration(type, recipe.getCookingTime())));
                    }
                }
            }
            return Optional.empty();
        }

        @Override
        public Optional<Integer> slotFor(ServerType type, ItemStack stack, Item selected, ServerLevel level) {
            SingleRecipeInput input = new SingleRecipeInput(stack);
            for (RecipeHolder<?> h : recipes(type, AbstractCookingRecipe.class, level)) {
                if (((AbstractCookingRecipe) h.value()).matches(input, level)) {
                    return Optional.of(-1);
                }
            }
            return Optional.empty();
        }

        @Override
        public boolean hasRecipeTime() {
            return true;
        }
    }

    /** Stonecutter: one input, the output chosen in the rack screen. */
    static final class Stonecutting implements MachineHandler {

        private static List<RecipeHolder<?>> matching(ServerType type, ItemStack stack, ServerLevel level) {
            SingleRecipeInput input = new SingleRecipeInput(stack);
            List<RecipeHolder<?>> out = new ArrayList<>();
            for (RecipeHolder<?> h : recipes(type, StonecutterRecipe.class, level)) {
                if (((StonecutterRecipe) h.value()).matches(input, level)) {
                    out.add(h);
                }
            }
            out.sort(Comparator.comparing(h -> BuiltInRegistries.ITEM.getKey(result(h, level).getItem()).toString()));
            return out;
        }

        private static ItemStack result(RecipeHolder<?> h, ServerLevel level) {
            return ((Recipe<?>) h.value()).getResultItem(level.registryAccess());
        }

        @Override
        public Optional<Operation> resolve(ServerType type, List<ItemStack> inputs, Item selected, ServerLevel level) {
            if (selected == null) {
                return Optional.empty();
            }
            for (ItemStack stack : inputs) {
                if (stack.isEmpty()) {
                    continue;
                }
                for (RecipeHolder<?> h : matching(type, stack, level)) {
                    StonecutterRecipe recipe = (StonecutterRecipe) h.value();
                    ItemStack result = recipe.assemble(new SingleRecipeInput(stack), level.registryAccess());
                    if (result.is(selected)) {
                        List<Need> needs = List.of(new Need(ItemKey.of(stack), 1));
                        return Optional.of(new Operation(token(h, needs), needs, List.of(result),
                                MachineHandler.duration(type, 1)));
                    }
                }
            }
            return Optional.empty();
        }

        @Override
        public Optional<Integer> slotFor(ServerType type, ItemStack stack, Item selected, ServerLevel level) {
            for (RecipeHolder<?> h : matching(type, stack, level)) {
                if (selected == null || result(h, level).is(selected)) {
                    return Optional.of(-1);
                }
            }
            return Optional.empty();
        }

        @Override
        public List<ItemStack> choices(ServerType type, List<ItemStack> inputs, ServerLevel level) {
            for (ItemStack stack : inputs) {
                if (!stack.isEmpty()) {
                    List<ItemStack> out = new ArrayList<>();
                    for (RecipeHolder<?> h : matching(type, stack, level)) {
                        ItemStack r = result(h, level);
                        if (out.stream().noneMatch(o -> o.is(r.getItem()))) {
                            out.add(r.copy());
                        }
                    }
                    return out;
                }
            }
            return List.of();
        }

        @Override
        public boolean hasRecipeTime() {
            return false;
        }
    }

    /** Smithing table: input slot 0 = template, 1 = base, 2 = addition. */
    static final class Smithing implements MachineHandler {

        /** Template, base, addition; one result. */
        private static final Layout LAYOUT = new Layout(3, 1, List.of());

        @Override
        public Layout layout(ServerType type) {
            return LAYOUT;
        }

        @Override
        public Optional<Operation> resolve(ServerType type, List<ItemStack> inputs, Item selected, ServerLevel level) {
            if (inputs.size() < 3) {
                return Optional.empty();
            }
            SmithingRecipeInput input = new SmithingRecipeInput(inputs.get(0), inputs.get(1), inputs.get(2));
            for (RecipeHolder<?> h : recipes(type, SmithingRecipe.class, level)) {
                SmithingRecipe recipe = (SmithingRecipe) h.value();
                if (recipe.matches(input, level)) {
                    ItemStack result = recipe.assemble(input, level.registryAccess());
                    if (result.isEmpty()) {
                        continue;
                    }
                    List<Need> needs = new ArrayList<>();
                    for (int i = 0; i < 3; i++) {
                        if (!inputs.get(i).isEmpty()) {
                            needs.add(new Need(ItemKey.of(inputs.get(i)), 1));
                        }
                    }
                    return Optional.of(new Operation(token(h, needs), needs, List.of(result), MachineHandler.duration(type, 1)));
                }
            }
            return Optional.empty();
        }

        @Override
        public Optional<Integer> slotFor(ServerType type, ItemStack stack, Item selected, ServerLevel level) {
            for (RecipeHolder<?> h : recipes(type, SmithingRecipe.class, level)) {
                SmithingRecipe recipe = (SmithingRecipe) h.value();
                if (recipe.isTemplateIngredient(stack)) {
                    return Optional.of(0);
                }
                if (recipe.isBaseIngredient(stack)) {
                    return Optional.of(1);
                }
                if (recipe.isAdditionIngredient(stack)) {
                    return Optional.of(2);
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
     * Crafting table recipes (the Assembler): inputs are a 3x3 grid (9 slots). Outputs are the result
     * and the remainders (an empty bucket for a milk bucket).
     */
    static final class Crafting implements MachineHandler {

        /** The 3x3 grid; the result, and a slot for what the recipe leaves behind (empty buckets). */
        private static final Layout LAYOUT = new Layout(9, 2, List.of());

        @Override
        public Layout layout(ServerType type) {
            return LAYOUT;
        }

        @Override
        public Optional<Operation> resolve(ServerType type, List<ItemStack> inputs, Item selected, ServerLevel level) {
            if (inputs.size() != 9 || inputs.stream().allMatch(ItemStack::isEmpty)) {
                return Optional.empty();
            }
            List<ItemStack> grid = inputs.stream().map(s -> s.copyWithCount(Math.min(1, s.getCount()))).toList();
            net.minecraft.world.item.crafting.CraftingInput input =
                    net.minecraft.world.item.crafting.CraftingInput.of(3, 3, grid);
            for (RecipeHolder<?> h : recipes(type, net.minecraft.world.item.crafting.CraftingRecipe.class, level)) {
                net.minecraft.world.item.crafting.CraftingRecipe recipe =
                        (net.minecraft.world.item.crafting.CraftingRecipe) h.value();
                if (!recipe.matches(input, level)) {
                    continue;
                }
                ItemStack result = recipe.assemble(input, level.registryAccess());
                if (result.isEmpty()) {
                    continue;
                }
                List<ItemStack> outputs = new ArrayList<>();
                outputs.add(result);
                for (ItemStack rest : recipe.getRemainingItems(input)) {
                    if (!rest.isEmpty()) {
                        outputs.add(rest);
                    }
                }
                List<Need> needs = new ArrayList<>();
                for (int i = 0; i < grid.size(); i++) {
                    if (!grid.get(i).isEmpty()) {
                        needs.add(new Need(ItemKey.of(grid.get(i)), 1, i)); // one from each grid slot
                    }
                }
                return Optional.of(new Operation(token(h, needs), needs, outputs, MachineHandler.duration(type, 1)));
            }
            return Optional.empty();
        }

        @Override
        public Optional<Integer> slotFor(ServerType type, ItemStack stack, Item selected, ServerLevel level) {
            return Optional.empty(); // never fed by a Chain: an item alone has no place in the grid
        }

        @Override
        public boolean hasRecipeTime() {
            return false;
        }
    }

    /** For tests and the type loader: the handler must allow the type's timing. */
    public static boolean timingOk(ServerType type) {
        MachineHandler h = HANDLERS.get(type.handler());
        return Objects.nonNull(h) && (type.ticksPerOperation() != ServerType.RECIPE_TIME || h.hasRecipeTime());
    }
}
