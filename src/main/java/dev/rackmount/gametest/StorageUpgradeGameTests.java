package dev.rackmount.gametest;

import dev.rackmount.Rackmount;
import dev.rackmount.content.blockentity.MachineRackBlockEntity;
import dev.rackmount.content.blockentity.ServerSlotState;
import dev.rackmount.content.blockentity.StorageRackBlockEntity;
import dev.rackmount.content.item.StorageServerItem;
import dev.rackmount.crafting.StorageServerUpgradeRecipe;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeType;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * Storage Server upgrades (DESIGN.md §8.2): a server crafted from the tier below keeps its ID, so the
 * contents follow it, and the old server is used up (no two items with one ID; CLAUDE.md rule 5).
 */
@GameTestHolder(Rackmount.MOD_ID)
@PrefixGameTestTemplate(false)
public final class StorageUpgradeGameTests {

    private StorageUpgradeGameTests() {
    }

    /** The T2 shell (GRG / RXR / GQG) around {@code centre}, as a 3x3 grid. */
    private static List<ItemStack> t2Grid(ItemStack centre) {
        List<ItemStack> grid = new ArrayList<>();
        Item[] shell = {Items.GOLD_INGOT, Items.REDSTONE, Items.GOLD_INGOT, Items.REDSTONE, null, Items.REDSTONE,
                Items.GOLD_INGOT, Items.QUARTZ, Items.GOLD_INGOT};
        for (Item item : shell) {
            grid.add(item == null ? centre.copy() : new ItemStack(item));
        }
        return grid;
    }

    private static Item server(String kind, int tier) {
        return net.minecraft.core.registries.BuiltInRegistries.ITEM.get(
                net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(Rackmount.MOD_ID, kind + "_storage_server_t" + tier));
    }

    private static ItemStack craft(GameTestHelper h, List<ItemStack> grid) {
        CraftingInput input = CraftingInput.of(3, 3, grid);
        RecipeHolder<?> recipe = h.getLevel().getRecipeManager().getRecipeFor(RecipeType.CRAFTING, input, h.getLevel())
                .orElse(null);
        h.assertTrue(recipe != null && recipe.value() instanceof StorageServerUpgradeRecipe, "recipe " + recipe);
        return ((StorageServerUpgradeRecipe) recipe.value()).assemble(input, h.getLevel().registryAccess());
    }

    /**
     * A blank server makes a blank one; each kind upgrades to its own kind. A used T1 holding 100
     * cobblestone becomes a T2 in the Assembler with the same ID, the T1 is used up, and the T2
     * mounts with the cobblestone still there.
     */
    @GameTest(template = "empty", batch = "storage_upgrade", timeoutTicks = 1200)
    public static void upgradedServerKeepsItsContents(GameTestHelper h) {
        CraftingGameTests.build(h, false);
        UUID[] id = new UUID[1];
        @SuppressWarnings("unchecked")
        CompletableFuture<Boolean>[] stored = new CompletableFuture[1];
        CraftingGameTests.State st = new CraftingGameTests.State();
        StorageRackBlockEntity storage = h.getBlockEntity(CraftingGameTests.STORAGE);
        h.startSequence()
                .thenExecute(() -> {
                    ItemStack blank = craft(h, t2Grid(new ItemStack(server("item", 1))));
                    h.assertTrue(blank.is(server("item", 2)) && StorageServerItem.id(blank).isEmpty(), "blank upgrade " + blank);
                    ItemStack fluid = craft(h, t2Grid(new ItemStack(server("fluid", 1))));
                    h.assertTrue(fluid.is(server("fluid", 2)), "a fluid T1 made " + fluid);
                })
                .thenWaitUntil(() -> CraftingGameTests.ready(h))
                .thenWaitUntil(() -> h.assertTrue(storage.slotState(0) == ServerSlotState.MOUNTED, "T1 not mounted"))
                .thenExecute(() -> stored[0] = CraftingGameTests.store(h, Map.of(Items.COBBLESTONE, 100L)))
                .thenWaitUntil(() -> h.assertTrue(stored[0].isDone() && stored[0].join(), "cobblestone not stored"))
                .thenExecute(() -> {
                    ItemStack t1 = storage.slots().removeItemNoUpdate(0);
                    id[0] = StorageServerItem.id(t1).orElseThrow();
                    ItemStack preview = craft(h, t2Grid(t1));
                    h.assertTrue(preview.is(server("item", 2)) && id[0].equals(StorageServerItem.id(preview).orElse(null)),
                            "the upgrade lost the ID: " + preview);
                    // Crafted for real, in the Assembler's grid: the T1 is used up.
                    MachineRackBlockEntity assembler = h.getBlockEntity(CraftingGameTests.ASSEMBLER);
                    List<ItemStack> grid = t2Grid(t1);
                    for (int i = 0; i < grid.size(); i++) {
                        assembler.slots().setItem(MachineRackBlockEntity.FIRST_INPUT + i, grid.get(i));
                    }
                })
                .thenWaitUntil(() -> {
                    MachineRackBlockEntity assembler = h.getBlockEntity(CraftingGameTests.ASSEMBLER);
                    h.assertTrue(assembler.outputs().stream().anyMatch(s -> s.is(server("item", 2))), "no T2 yet");
                })
                .thenExecute(() -> {
                    MachineRackBlockEntity assembler = h.getBlockEntity(CraftingGameTests.ASSEMBLER);
                    int withId = 0;
                    ItemStack t2 = ItemStack.EMPTY;
                    for (int i = MachineRackBlockEntity.FIRST_INPUT; i < MachineRackBlockEntity.SLOTS; i++) {
                        ItemStack s = assembler.slots().getItem(i);
                        if (id[0].equals(StorageServerItem.id(s).orElse(null))) {
                            withId += s.getCount();
                            if (s.is(server("item", 2))) {
                                t2 = s;
                            }
                        }
                    }
                    h.assertTrue(withId == 1 && !t2.isEmpty(), withId + " items hold the ID; the T1 was not used up");
                    ItemStack taken = t2.copy();
                    t2.setCount(0);
                    assembler.setChanged();
                    storage.slots().setItem(0, taken);
                })
                .thenWaitUntil(() -> h.assertTrue(storage.slotState(0) == ServerSlotState.MOUNTED, "T2 not mounted"))
                .thenWaitUntil(() -> CraftingGameTests.expectStored(h, st.probe, Map.of(Items.COBBLESTONE, 100L)))
                .thenExecute(() -> h.assertTrue(((StorageServerItem) storage.server(0).getItem()).capacity()
                        == ((StorageServerItem) server("item", 2)).capacity(), "not a T2"))
                .thenSucceed();
    }
}
