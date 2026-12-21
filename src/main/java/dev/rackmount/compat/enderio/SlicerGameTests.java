package dev.rackmount.compat.enderio;

import static dev.rackmount.compat.enderio.EnderIOGameTests.build;
import static dev.rackmount.compat.enderio.EnderIOGameTests.count;
import static dev.rackmount.compat.enderio.EnderIOGameTests.eio;
import static dev.rackmount.compat.enderio.EnderIOGameTests.install;
import static dev.rackmount.compat.enderio.EnderIOGameTests.rack;
import static dev.rackmount.compat.enderio.EnderIOGameTests.ready;
import static dev.rackmount.compat.enderio.EnderIOGameTests.type;
import static dev.rackmount.compat.enderio.EnderIOGameTests.upgrades;

import dev.rackmount.Rackmount;
import dev.rackmount.content.RackmountItems;
import dev.rackmount.content.blockentity.MachineRackBlockEntity;
import dev.rackmount.content.blockentity.MachineStatus;
import dev.rackmount.content.item.MachineServerItem;
import dev.rackmount.crafting.EncodedPattern;
import dev.rackmount.data.ServerType;
import dev.rackmount.gametest.CraftingGameTests;
import dev.rackmount.processing.MachineHandler;
import dev.rackmount.processing.MachineHandlers;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * The Slice'n'Splice Machine Server (Phase 22): positional recipes, and the axe and shears it
 * needs and wears, on its own slots and lent to a crafting job. Registered with EnderIO's tests
 * (no {@code @GameTestHolder}; CLAUDE.md rule 7).
 */
@PrefixGameTestTemplate(false)
public final class SlicerGameTests {

    private static final String NS = Rackmount.MOD_ID;
    private static final ResourceLocation TYPE = ResourceLocation.fromNamespaceAndPath(NS, "enderio_slice_and_splice");
    private static final int CAP = MachineRackBlockEntity.FIRST_UPGRADE;
    private static final int AXE = MachineRackBlockEntity.FIRST_UPGRADE + 1;
    private static final int SHEARS = MachineRackBlockEntity.FIRST_UPGRADE + 2;

    private SlicerGameTests() {
    }

    /** skeletal_contractor.json, in its slot order: soularium, skull, soularium, flesh, basic capacitor, flesh. */
    private static List<ItemStack> contractorInputs(int n) {
        Item soularium = eio("soularium_ingot");
        return List.of(new ItemStack(soularium, n), new ItemStack(Items.SKELETON_SKULL, n), new ItemStack(soularium, n),
                new ItemStack(Items.ROTTEN_FLESH, n), new ItemStack(eio("basic_capacitor"), n), new ItemStack(Items.ROTTEN_FLESH, n));
    }

    /** {@code item} with {@code left} uses left before it breaks. */
    private static ItemStack worn(Item item, int left) {
        ItemStack s = new ItemStack(item);
        s.setDamageValue(s.getMaxDamage() - left);
        return s;
    }

    private static int left(ItemStack s) {
        return s.isEmpty() ? 0 : s.getMaxDamage() - s.getDamageValue();
    }

    private static MachineHandler handler() {
        return MachineHandlers.get(type("slice_and_splice").handler()).orElseThrow();
    }

    /**
     * Six inputs (each from its own slot), one output, a capacitor slot and two tool slots. Tools are
     * any mod's (not upgrades: hard rule 12 is for upgrades), an axe better than wood; they set how
     * many operations may run and wear by one each until they break.
     */
    @GameTest(template = "empty", templateNamespace = NS, batch = "slicer22", timeoutTicks = 100)
    public static void slicerSlotsRecipesAndTools(GameTestHelper h) {
        ServerType type = type("slice_and_splice");
        MachineHandler slicer = handler();
        MachineHandler.Layout layout = slicer.layout(type);
        h.assertTrue(layout.inputs() == 6 && layout.outputs() == 1 && layout.upgrades().size() == 3
                && layout.upgrades().get(0).kind().equals(EnderIOHandlers.CAPACITOR) && !layout.upgrades().get(0).tool()
                && layout.upgrades().get(1).kind().equals(EnderIOHandlers.AXE) && layout.upgrades().get(1).tool()
                && layout.upgrades().get(2).kind().equals(EnderIOHandlers.SHEARS) && layout.upgrades().get(2).tool(),
                "Slice'n'Splice slots " + layout);
        // Rule 12 still holds for the capacitor slot; the tool slots take vanilla (any mod's) tools.
        Item speed = BuiltInRegistries.ITEM.get(ResourceLocation.fromNamespaceAndPath("mekanism", "upgrade_speed"));
        if (speed != Items.AIR) {
            h.assertTrue(!layout.upgrades().get(0).ownMod(new ItemStack(speed)), "a Mekanism upgrade fits the capacitor slot");
        }
        h.assertTrue(layout.upgrades().get(1).ownMod(new ItemStack(Items.IRON_AXE))
                && layout.upgrades().get(2).ownMod(new ItemStack(Items.SHEARS)), "the tool slots refuse vanilla tools");
        h.assertTrue(slicer.acceptsUpgrade(type, 1, new ItemStack(Items.IRON_AXE))
                && slicer.acceptsUpgrade(type, 1, new ItemStack(Items.NETHERITE_AXE))
                && !slicer.acceptsUpgrade(type, 1, new ItemStack(Items.WOODEN_AXE))
                && !slicer.acceptsUpgrade(type, 1, new ItemStack(Items.SHEARS))
                && slicer.acceptsUpgrade(type, 2, new ItemStack(Items.SHEARS))
                && !slicer.acceptsUpgrade(type, 2, new ItemStack(Items.IRON_AXE))
                && slicer.acceptsUpgrade(type, 0, new ItemStack(eio("octadic_capacitor")))
                && !slicer.acceptsUpgrade(type, 0, new ItemStack(Items.SHEARS)), "the slots accept the wrong items");

        // Each ingredient in its own place: the recipe's order works, another order does not.
        List<ItemStack> in = contractorInputs(3);
        MachineHandler.Operation op = slicer.resolve(type, in, null, h.getLevel()).orElse(null);
        h.assertTrue(op != null && op.outputs().size() == 1 && op.outputs().get(0).is(eio("skeletal_contractor")),
                "no skeletal contractor from " + in);
        h.assertTrue(op.needs().size() == 6 && op.needs().stream().allMatch(n -> n.count() == 1)
                && op.needs().get(1).slot() == 1 && op.needs().get(4).slot() == 4, "needs " + op.needs());
        List<ItemStack> swapped = new ArrayList<>(in);
        swapped.set(0, in.get(1));
        swapped.set(1, in.get(0));
        h.assertTrue(slicer.resolve(type, swapped, null, h.getLevel()).isEmpty(), "a swapped order made a recipe");
        // A Terminal's nine-slot grid: the sixth slot is the last place.
        List<ItemStack> nine = new ArrayList<>(in);
        nine.add(ItemStack.EMPTY);
        nine.add(ItemStack.EMPTY);
        nine.add(ItemStack.EMPTY);
        h.assertTrue(slicer.resolve(type, nine, null, h.getLevel()).map(o -> o.token() == op.token()).orElse(false),
                "a nine-slot grid gave another operation");
        nine.set(7, new ItemStack(Items.DIRT));
        h.assertTrue(slicer.resolve(type, nine, null, h.getLevel()).isEmpty(), "an item past the sixth slot was ignored");

        // The Terminal encodes a pattern with each input in its place, gaps kept.
        List<ItemStack> exact = dev.rackmount.content.menu.TerminalMenu.exactInputs(op.needs());
        h.assertTrue(slicer.resolve(type, exact, null, h.getLevel()).map(o -> o.token() == op.token()).orElse(false),
                "the encoded inputs " + exact + " lost the recipe");
        List<ItemStack> gaps = dev.rackmount.content.menu.TerminalMenu.exactInputs(List.of(
                new MachineHandler.Need(op.needs().get(1).key(), 1, 1), new MachineHandler.Need(op.needs().get(4).key(), 1, 4)));
        h.assertTrue(gaps.size() == 5 && gaps.get(0).isEmpty() && gaps.get(1).is(Items.SKELETON_SKULL)
                && gaps.get(2).isEmpty() && gaps.get(3).isEmpty() && gaps.get(4).is(eio("basic_capacitor")), "gaps " + gaps);

        // Tools: no operation without both; as many as the most worn allows.
        h.assertTrue(slicer.toolOps(type, upgrades(ItemStack.EMPTY, new ItemStack(Items.IRON_AXE), ItemStack.EMPTY)) == 0,
                "runs without shears");
        h.assertTrue(slicer.toolOps(type, upgrades(ItemStack.EMPTY, ItemStack.EMPTY, new ItemStack(Items.SHEARS))) == 0,
                "runs without an axe");
        h.assertTrue(slicer.toolOps(type, upgrades(ItemStack.EMPTY, worn(Items.IRON_AXE, 5), worn(Items.SHEARS, 3))) == 3,
                "tool operations " + slicer.toolOps(type, upgrades(ItemStack.EMPTY, worn(Items.IRON_AXE, 5), worn(Items.SHEARS, 3))));
        MachineHandler.UpgradeUse use = slicer.wear(type, 3,
                upgrades(ItemStack.EMPTY, worn(Items.IRON_AXE, 5), worn(Items.SHEARS, 3)), h.getLevel());
        h.assertTrue(use != null && left(use.slots().get(1)) == 2 && use.slots().get(1).is(Items.IRON_AXE)
                && use.slots().get(2).isEmpty(), "after 3 operations: " + (use == null ? null : use.slots()));
        // The capacitor makes it faster, as other EnderIO machines.
        MachineHandler.Upgraded fast = slicer.upgrade(type, op, upgrades(new ItemStack(eio("octadic_capacitor"))), false);
        h.assertTrue(fast.op().duration() < op.duration() && fast.energyFactor() > 1, "octadic: " + fast.op().duration());
        h.succeed();
    }

    /**
     * Without tools the rack waits ("needs tools") and takes nothing. With an axe that has two uses
     * left it runs exactly two of the three operations: the axe breaks, the shears wear by two, and
     * every input is either still there or in a skeletal contractor (CLAUDE.md rule 5).
     */
    @GameTest(template = "empty", templateNamespace = NS, batch = "slicer22", timeoutTicks = 2400)
    public static void slicerNeedsToolsAndWearsThem(GameTestHelper h) {
        build(h);
        Item contractor = eio("skeletal_contractor");
        h.startSequence()
                .thenWaitUntil(() -> ready(h))
                .thenExecute(() -> install(h, "slice_and_splice", contractorInputs(3).toArray(ItemStack[]::new)))
                .thenWaitUntil(() -> h.assertTrue(rack(h).status() == MachineStatus.NO_TOOLS, "status " + rack(h).status()))
                .thenIdle(40)
                .thenExecute(() -> {
                    h.assertTrue(count(h, Items.SKELETON_SKULL) == 3 && count(h, contractor) == 0, "ran without tools");
                    rack(h).slots().setItem(AXE, worn(Items.IRON_AXE, 2));
                    rack(h).slots().setItem(SHEARS, new ItemStack(Items.SHEARS));
                })
                .thenWaitUntil(() -> h.assertTrue(count(h, contractor) == 2, "contractors " + count(h, contractor)))
                .thenWaitUntil(() -> h.assertTrue(rack(h).status() == MachineStatus.NO_TOOLS, "status " + rack(h).status()))
                .thenIdle(40)
                .thenExecute(() -> {
                    h.assertTrue(count(h, contractor) == 2, "contractors " + count(h, contractor));
                    h.assertTrue(rack(h).slots().getItem(AXE).isEmpty(), "the axe did not break: " + rack(h).slots().getItem(AXE));
                    ItemStack shears = rack(h).slots().getItem(SHEARS);
                    h.assertTrue(shears.is(Items.SHEARS) && shears.getDamageValue() == 2, "shears " + shears + " damage "
                            + shears.getDamageValue());
                    h.assertTrue(count(h, Items.SKELETON_SKULL) == 1 && count(h, Items.ROTTEN_FLESH) == 2
                            && count(h, eio("soularium_ingot")) == 2 && count(h, eio("basic_capacitor")) == 1,
                            "inputs left do not match two operations");
                })
                .thenSucceed();
    }

    /**
     * A tool taken out while an operation runs: the operation's items are not made and the tool is
     * not written back to the slot, so nothing is duplicated (CLAUDE.md rule 5).
     */
    @GameTest(template = "empty", templateNamespace = NS, batch = "slicer22", timeoutTicks = 1200)
    public static void slicerToolTakenMidOperationIsNotDuplicated(GameTestHelper h) {
        build(h);
        Item contractor = eio("skeletal_contractor");
        ItemStack[] taken = new ItemStack[1];
        h.startSequence()
                .thenWaitUntil(() -> ready(h))
                .thenExecute(() -> {
                    install(h, "slice_and_splice", contractorInputs(2).toArray(ItemStack[]::new));
                    rack(h).slots().setItem(AXE, new ItemStack(Items.IRON_AXE));
                    rack(h).slots().setItem(SHEARS, new ItemStack(Items.SHEARS));
                })
                .thenWaitUntil(() -> h.assertTrue(rack(h).status() == MachineStatus.RUNNING, "status " + rack(h).status()))
                .thenExecute(() -> taken[0] = rack(h).slots().removeItemNoUpdate(AXE))
                .thenIdle(400) // past when the operation would have finished
                .thenExecute(() -> {
                    h.assertTrue(taken[0].is(Items.IRON_AXE) && taken[0].getDamageValue() == 0, "taken axe " + taken[0]);
                    h.assertTrue(rack(h).slots().getItem(AXE).isEmpty(), "an axe came back: " + rack(h).slots().getItem(AXE));
                    h.assertTrue(rack(h).slots().getItem(SHEARS).getDamageValue() == 0, "the shears wore without an axe");
                    h.assertTrue(count(h, contractor) == 0 && count(h, Items.SKELETON_SKULL) == 2,
                            "an operation ran without an axe");
                    h.assertTrue(rack(h).status() == MachineStatus.NO_TOOLS, "status " + rack(h).status());
                })
                .thenSucceed();
    }

    /**
     * Lent to a crafting job, the rack needs its tools too and wears them by the job's operations;
     * its item slots stay empty and the job gets exactly its contractors.
     */
    @GameTest(template = "empty", templateNamespace = NS, batch = "slicer22_lent", timeoutTicks = 2400)
    public static void lentSlicerNeedsAndWearsItsTools(GameTestHelper h) {
        CraftingGameTests.build(h, true);
        MachineRackBlockEntity rack = CraftingGameTests.machine(h, CraftingGameTests.FURNACE);
        rack.slots().setItem(MachineRackBlockEntity.SERVER, MachineServerItem.of(RackmountItems.MACHINE_SERVER.get(), TYPE));
        Item contractor = eio("skeletal_contractor");
        List<ItemStack> one = contractorInputs(1);
        CraftingGameTests.addPatterns(h, EncodedPattern.processing(TYPE, one, List.of(new ItemStack(contractor)), null));
        CraftingGameTests.State st = new CraftingGameTests.State();
        CraftingGameTests.requestCraft(h, st, Map.of(eio("soularium_ingot"), 4L, Items.SKELETON_SKULL, 2L,
                        Items.ROTTEN_FLESH, 4L, eio("basic_capacitor"), 2L), contractor, 2)
                .thenExecute(() -> CraftingGameTests.start(h, st))
                .thenWaitUntil(() -> h.assertTrue(rack.status() == MachineStatus.NO_TOOLS, "lent rack is " + rack.status()))
                .thenIdle(40)
                .thenExecute(() -> {
                    h.assertTrue(rack.status() == MachineStatus.NO_TOOLS, "the lent rack ran without tools: " + rack.status());
                    rack.slots().setItem(AXE, new ItemStack(Items.DIAMOND_AXE));
                    rack.slots().setItem(SHEARS, new ItemStack(Items.SHEARS));
                })
                .thenWaitUntil(() -> CraftingGameTests.noJobs(h))
                .thenWaitUntil(() -> CraftingGameTests.expectStored(h, st.probe, Map.of(contractor, 2L)))
                .thenExecute(() -> {
                    h.assertTrue(rack.slots().getItem(AXE).getDamageValue() == 2 && rack.slots().getItem(SHEARS).getDamageValue() == 2,
                            "tools after a lent job: axe " + rack.slots().getItem(AXE).getDamageValue() + ", shears "
                                    + rack.slots().getItem(SHEARS).getDamageValue());
                    for (int i = MachineRackBlockEntity.FIRST_INPUT; i < CAP; i++) {
                        h.assertTrue(rack.slots().getItem(i).isEmpty(), "a lent rack got items in slot " + i);
                    }
                    CraftingGameTests.removePlayer(h, st.player);
                })
                .thenSucceed();
    }
}
