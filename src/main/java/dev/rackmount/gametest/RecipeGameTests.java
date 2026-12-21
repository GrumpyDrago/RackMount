package dev.rackmount.gametest;

import dev.rackmount.Rackmount;
import dev.rackmount.content.RackmountDataComponents;
import dev.rackmount.content.RackmountItems;
import dev.rackmount.content.item.StorageServerItem;
import dev.rackmount.storage.StorageKind;
import dev.rackmount.data.ServerType;
import dev.rackmount.data.ServerTypes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeType;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * Phase 12 (DESIGN.md §13): every block and item a player should make has a crafting recipe from
 * vanilla materials; every built-in server type has its Machine Server recipe; Chemical Storage
 * Servers have one only with Mekanism; the recipes craft what they say.
 */
@GameTestHolder(Rackmount.MOD_ID)
@PrefixGameTestTemplate(false)
public final class RecipeGameTests {

    /** Made another way: creative only (Load Bank), or by the Pattern Terminal (Encoded Pattern). */
    private static final Set<String> NO_RECIPE = Set.of("load_bank_rack", "encoded_pattern", "machine_server");

    private RecipeGameTests() {
    }

    private static List<RecipeHolder<CraftingRecipe>> recipes(GameTestHelper h) {
        return h.getLevel().getRecipeManager().getAllRecipesFor(RecipeType.CRAFTING);
    }

    private static ItemStack result(GameTestHelper h, RecipeHolder<CraftingRecipe> r) {
        return r.value().getResultItem(h.getLevel().registryAccess());
    }

    @GameTest(template = "empty")
    public static void everyItemHasARecipe(GameTestHelper h) {
        Set<Item> made = new HashSet<>();
        for (RecipeHolder<CraftingRecipe> r : recipes(h)) {
            made.add(result(h, r).getItem());
        }
        boolean mekanism = ModList.get().isLoaded("mekanism");
        boolean teamMod = ModList.get().isLoaded("ftbteams") || ModList.get().isLoaded("openpartiesandclaims");
        List<String> missing = new ArrayList<>();
        List<String> unexpected = new ArrayList<>();
        for (Item item : BuiltInRegistries.ITEM) {
            ResourceLocation id = BuiltInRegistries.ITEM.getKey(item);
            if (!id.getNamespace().equals(Rackmount.MOD_ID) || NO_RECIPE.contains(id.getPath())) {
                continue;
            }
            boolean chemical = item instanceof StorageServerItem s && s.kind() == StorageKind.CHEMICAL;
            boolean teamCard = item == dev.rackmount.content.RackmountItems.TEAM_ACCESS_CARD.get();
            boolean wanted = (!chemical || mekanism) && (!teamCard || teamMod); // only with their mods
            if (wanted && !made.contains(item)) {
                missing.add(id.toString());
            } else if (!wanted && made.contains(item)) {
                unexpected.add(id.toString());
            }
        }
        h.assertTrue(missing.isEmpty(), "no crafting recipe for " + missing);
        h.assertTrue(unexpected.isEmpty(), "recipes without their mod: " + unexpected);
        for (String id : NO_RECIPE) {
            if (!id.equals("machine_server")) {
                Item item = BuiltInRegistries.ITEM.get(ResourceLocation.fromNamespaceAndPath(Rackmount.MOD_ID, id));
                h.assertFalse(made.contains(item), id + " should have no recipe");
            }
        }
        h.succeed();
    }

    @GameTest(template = "empty")
    public static void everyServerTypeHasAMachineServerRecipe(GameTestHelper h) {
        Map<ResourceLocation, ServerType> types = ServerTypes.all();
        h.assertTrue(types.containsKey(ResourceLocation.fromNamespaceAndPath(Rackmount.MOD_ID, "furnace")),
                "server types not loaded");
        Set<ResourceLocation> made = new HashSet<>();
        for (RecipeHolder<CraftingRecipe> r : recipes(h)) {
            ItemStack out = result(h, r);
            if (out.is(RackmountItems.MACHINE_SERVER.get())) {
                ResourceLocation type = out.get(RackmountDataComponents.SERVER_TYPE.get());
                h.assertTrue(type != null, "Machine Server recipe " + r.id() + " has no server type");
                h.assertTrue(types.containsKey(type), r.id() + " makes unknown type " + type);
                h.assertTrue(made.add(type), "two recipes make " + type);
            }
        }
        List<ResourceLocation> missing = new ArrayList<>();
        for (ResourceLocation id : types.keySet()) {
            // The test-only fluid type is added by other tests and has no recipe on purpose.
            if (id.getNamespace().equals(Rackmount.MOD_ID) && !made.contains(id) && !id.equals(FluidMachineGameTests.TYPE)) {
                missing.add(id);
            }
        }
        Collections.sort(missing);
        h.assertTrue(missing.isEmpty(), "no Machine Server recipe for " + missing);
        h.succeed();
    }

    /** Crafts in a 3x3 grid; empty strings are empty slots. */
    private static Optional<ItemStack> craft(GameTestHelper h, List<ItemStack> grid, List<ItemStack> remainders) {
        CraftingInput input = CraftingInput.of(3, 3, grid);
        var level = h.getLevel();
        return level.getRecipeManager().getRecipeFor(RecipeType.CRAFTING, input, level).map(r -> {
            remainders.addAll(r.value().getRemainingItems(input));
            return r.value().assemble(input, level.registryAccess());
        });
    }

    private static List<ItemStack> grid(Item... items) {
        List<ItemStack> out = new ArrayList<>();
        for (Item i : items) {
            out.add(i == Items.AIR ? ItemStack.EMPTY : new ItemStack(i));
        }
        return out;
    }

    @GameTest(template = "empty")
    public static void recipesCraftWhatTheySay(GameTestHelper h) {
        Item i = Items.IRON_INGOT;
        Item r = Items.REDSTONE;
        Item c = RackmountItems.CABLES.get(dev.rackmount.core.network.NodeColor.NONE).get();
        List<ItemStack> rest = new ArrayList<>();
        // A Furnace in a tier 1 shell is a Furnace Server.
        ItemStack server = craft(h, grid(i, r, i, i, Items.FURNACE, i, i, c, i), rest).orElseThrow(
                () -> new net.minecraft.gametest.framework.GameTestAssertException("no Furnace Server recipe"));
        h.assertTrue(server.is(RackmountItems.MACHINE_SERVER.get()), "made " + server);
        h.assertTrue(ResourceLocation.fromNamespaceAndPath(Rackmount.MOD_ID, "furnace")
                .equals(server.get(RackmountDataComponents.SERVER_TYPE.get())), "type " + server.getComponents());
        // A crafted Storage Server has no storage id yet: it gets one when first mounted (rule 6).
        ItemStack storage = craft(h, grid(i, r, i, r, Items.CHEST, r, i, i, i), rest).orElseThrow(
                () -> new net.minecraft.gametest.framework.GameTestAssertException("no Item Storage Server T1 recipe"));
        h.assertTrue(storage.getItem() instanceof StorageServerItem s && s.kind() == StorageKind.ITEM && s.tier() == 1,
                "made " + storage);
        h.assertTrue(StorageServerItem.id(storage).isEmpty(), "crafted server already has an id");
        // Eight cables of any color and a dye recolor them; a water bucket washes the color out.
        Item red = RackmountItems.CABLES.get(dev.rackmount.core.network.NodeColor.RED).get();
        ItemStack dyed = craft(h, grid(c, c, c, c, Items.RED_DYE, c, c, red, c), rest).orElseThrow(
                () -> new net.minecraft.gametest.framework.GameTestAssertException("no red cable recipe"));
        h.assertTrue(dyed.is(red) && dyed.getCount() == 8, "made " + dyed);
        rest.clear();
        ItemStack washed = craft(h, grid(red, red, red, red, Items.WATER_BUCKET, red, red, red, red), rest).orElseThrow(
                () -> new net.minecraft.gametest.framework.GameTestAssertException("no cable washing recipe"));
        h.assertTrue(washed.is(c) && washed.getCount() == 8, "made " + washed);
        h.assertTrue(rest.stream().anyMatch(s -> s.is(Items.BUCKET)), "the bucket is kept: " + rest);
        // Tier upgrades: a Memory Module T2 is made from a T1.
        ItemStack mem1 = new ItemStack(RackmountItems.COMPUTE_MODULES.get(0).get());
        List<ItemStack> g = grid(r, Items.GOLD_INGOT, r, Items.GOLD_INGOT, Items.AIR, Items.GOLD_INGOT, r, Items.GOLD_INGOT, r);
        g.set(4, mem1);
        ItemStack mem2 = craft(h, g, rest).orElseThrow(
                () -> new net.minecraft.gametest.framework.GameTestAssertException("no Memory Module T2 recipe"));
        h.assertTrue(mem2.is(RackmountItems.COMPUTE_MODULES.get(1).get()), "made " + mem2);
        h.succeed();
    }
}
