package dev.rackmount.compat.mekanism;

import dev.rackmount.Rackmount;
import dev.rackmount.content.RackmountBlocks;
import dev.rackmount.content.RackmountItems;
import dev.rackmount.content.blockentity.MachineRackBlockEntity;
import dev.rackmount.content.blockentity.MachineStatus;
import dev.rackmount.content.item.MachineServerItem;
import dev.rackmount.content.menu.MachineRackMenu;
import dev.rackmount.crafting.EncodedPattern;
import dev.rackmount.data.ServerType;
import dev.rackmount.data.ServerTypes;
import dev.rackmount.gametest.CraftingGameTests;
import dev.rackmount.gametest.RuntimeGameTests;
import dev.rackmount.processing.MachineHandler.Layout;
import dev.rackmount.processing.MachineHandlers;
import dev.rackmount.core.processing.MachineGroup;
import dev.rackmount.world.GroupEditor;
import dev.rackmount.world.MachineGroups;
import dev.rackmount.world.NetworkKey;
import dev.rackmount.world.NetworkManager;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Random;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * Phase 18 acceptance tests (DESIGN.md §7.8, §15): Mekanism factories as Machine Servers. Each lane
 * runs on its own, the auto-sort toggle spreads a stack over the lanes, patterns for the plain
 * machine run on its factories, and no item is made or lost while a player moves items and
 * toggles sorting during work (CLAUDE.md rule 5).
 *
 * <p>Registered through {@code RegisterGameTestsEvent} only when Mekanism is loaded (no
 * {@code @GameTestHolder}, see {@link MekanismGameTests}).
 */
@PrefixGameTestTemplate(false)
public final class MekanismFactoryGameTests {

    private static final String NS = Rackmount.MOD_ID;
    private static final BlockPos CONTROLLER = new BlockPos(1, 1, 1);
    private static final BlockPos RACK = CONTROLLER.east();
    private static final int TICKS = 200; // the enrichment chamber's, from its server type

    private MekanismFactoryGameTests() {
    }

    // ---- helpers ---------------------------------------------------------------------------------

    private static Item mek(String path) {
        Item item = BuiltInRegistries.ITEM.get(ResourceLocation.fromNamespaceAndPath("mekanism", path));
        if (item == Items.AIR) {
            throw new GameTestAssertException("no item mekanism:" + path);
        }
        return item;
    }

    private static ResourceLocation id(String name) {
        return ResourceLocation.fromNamespaceAndPath(NS, "mekanism_" + name);
    }

    private static ServerType type(String name) {
        return ServerTypes.get(id(name)).orElseThrow(() -> new GameTestAssertException("no server type mekanism_" + name));
    }

    private static Layout layout(String name) {
        ServerType t = type(name);
        return MachineHandlers.get(t.handler()).orElseThrow().layout(t);
    }

    private static ItemStack server(String name) {
        return MachineServerItem.of(RackmountItems.MACHINE_SERVER.get(), id(name));
    }

    /** A powered Controller with one Machine Rack holding {@code name}. */
    private static void build(GameTestHelper h, String name) {
        h.setBlock(CONTROLLER, RackmountBlocks.CONTROLLER.get());
        h.setBlock(RACK, RackmountBlocks.MACHINE_RACK.get());
        RuntimeGameTests.powerEachTick(h, CONTROLLER);
        rack(h).slots().setItem(MachineRackBlockEntity.SERVER, server(name));
    }

    private static void ready(GameTestHelper h) {
        h.assertTrue(NetworkManager.get(h.getLevel()).power(h.absolutePos(CONTROLLER)).map(p -> p.online()).orElse(false),
                "network not online yet");
        h.assertTrue(NetworkManager.get(h.getLevel()).machineCount(h.absolutePos(CONTROLLER)).orElse(0) == 1,
                "machine rack not registered yet");
    }

    private static MachineRackBlockEntity rack(GameTestHelper h) {
        return h.getBlockEntity(RACK);
    }

    private static int count(MachineRackBlockEntity rack, Item item) {
        int n = 0;
        Container c = rack.slots();
        for (int i = MachineRackBlockEntity.FIRST_INPUT; i < MachineRackBlockEntity.SLOTS; i++) {
            if (c.getItem(i).is(item)) {
                n += c.getItem(i).getCount();
            }
        }
        return n;
    }

    /** The input slots (of the rack's lanes) that hold something. */
    private static int filledLanes(MachineRackBlockEntity rack) {
        int n = 0;
        for (int lane = 0; lane < rack.layout().lanes(); lane++) {
            n += rack.slots().getItem(MachineRackBlockEntity.FIRST_INPUT + lane).isEmpty() ? 0 : 1;
        }
        return n;
    }

    // ---- layouts and stand-ins ------------------------------------------------------------------------

    /**
     * Each factory has its tier's lanes (3, 5, 7, 9) of its plain machine's slots, the Combining
     * Factory's lanes share one extra slot, and factories take their machine's upgrades. A factory
     * stands in for its plain machine (same handler and recipe types), not for another machine.
     */
    @GameTest(template = "empty", templateNamespace = NS, batch = "factories18", timeoutTicks = 100)
    public static void factoryLayoutsAndStandIns(GameTestHelper h) {
        int[] tiers = {3, 5, 7, 9};
        String[] names = {"basic", "advanced", "elite", "ultimate"};
        for (int t = 0; t < 4; t++) {
            for (String kind : List.of("smelting", "enriching", "crushing", "compressing", "combining", "purifying",
                    "injecting", "infusing", "sawing")) {
                Layout l = layout(names[t] + "_" + kind + "_factory");
                h.assertTrue(l.lanes() == tiers[t] && l.isFactory(), names[t] + " " + kind + " factory: " + l);
            }
        }
        Layout smelting = layout("ultimate_smelting_factory");
        h.assertTrue(smelting.inputs() == 1 && smelting.outputs() == 1 && smelting.inputSlots() == 9
                && smelting.outputSlots() == 9 && smelting.sharedInputs() == 0, "ultimate smelting factory " + smelting);
        h.assertTrue(smelting.upgrades().stream().map(u -> u.kind().getPath()).toList().equals(List.of("speed", "energy")),
                "ultimate smelting factory upgrades " + smelting.upgrades());
        Layout combining = layout("basic_combining_factory");
        h.assertTrue(combining.inputs() == 1 && combining.sharedInputs() == 1 && combining.inputSlots() == 4,
                "basic combining factory " + combining);
        h.assertTrue(Arrays.equals(combining.laneInputs(2), new int[] {2, 3}), "lane 2 takes "
                + Arrays.toString(combining.laneInputs(2)));
        Layout sawing = layout("elite_sawing_factory");
        h.assertTrue(sawing.outputs() == 2 && sawing.outputSlots() == 14, "elite sawing factory " + sawing);
        h.assertTrue(Arrays.equals(sawing.laneOutputs(3), new int[] {6, 7}), "lane 3 gives into "
                + Arrays.toString(sawing.laneOutputs(3)));
        h.assertTrue(!layout("enrichment_chamber").isFactory(), "the plain machine has lanes");
        h.assertTrue(layout("elite_purifying_factory").upgrades().size() == 3,
                "the purifying factory takes chemical upgrades");

        h.assertTrue(type("ultimate_smelting_factory").standsInFor(type("energized_smelter")),
                "the smelting factory does not run smelter patterns");
        h.assertTrue(type("basic_combining_factory").standsInFor(type("combiner")), "the combining factory does not run combiner patterns");
        h.assertTrue(!type("ultimate_smelting_factory").standsInFor(type("crusher")), "the smelting factory runs crusher patterns");
        h.assertTrue(!type("ultimate_enriching_factory").standsInFor(type("crusher")), "the enriching factory runs crusher patterns");
        h.succeed();
    }

    // ---- lanes run side by side -------------------------------------------------------------------

    /**
     * Nine ores dropped in one slot of an Ultimate Enriching Factory are spread over its nine lanes
     * (auto-sort is on by default) and enriched together: about one operation's time, not nine.
     */
    @GameTest(template = "empty", templateNamespace = NS, batch = "factories18", timeoutTicks = 1500)
    public static void lanesRunSideBySide(GameTestHelper h) {
        build(h, "ultimate_enriching_factory");
        long[] started = new long[1];
        h.startSequence()
                .thenWaitUntil(() -> ready(h))
                .thenExecute(() -> {
                    h.assertTrue(rack(h).autoSort(), "auto-sort is off on a new rack");
                    h.assertTrue(rack(h).layout().lanes() == 9, "rack layout " + rack(h).layout());
                    rack(h).slots().setItem(MachineRackBlockEntity.FIRST_INPUT, new ItemStack(Items.IRON_ORE, 9));
                    started[0] = h.getTick();
                })
                .thenWaitUntil(() -> h.assertTrue(filledLanes(rack(h)) == 9, "ore in " + filledLanes(rack(h)) + " lanes"))
                .thenWaitUntil(() -> {
                    int running = 0;
                    for (int lane = 0; lane < 9; lane++) {
                        running += rack(h).laneProgress(lane) > 0 ? 1 : 0;
                    }
                    h.assertTrue(running == 9, running + " lanes show progress");
                })
                .thenWaitUntil(() -> h.assertTrue(count(rack(h), mek("dust_iron")) == 18, "dust " + count(rack(h), mek("dust_iron"))))
                .thenExecute(() -> {
                    long took = h.getTick() - started[0];
                    h.assertTrue(took < 2 * TICKS, "9 ores took " + took + " ticks");
                    h.assertTrue(count(rack(h), Items.IRON_ORE) == 0, "ore left");
                })
                .thenSucceed();
    }

    // ---- the auto-sort toggle -------------------------------------------------------------------------

    /**
     * The rack screen's Sort button turns auto-sort off: a stack stays in its lane and is worked one
     * at a time. Turned back on, the rest is spread over the free lanes.
     */
    @GameTest(template = "empty", templateNamespace = NS, batch = "factories18", timeoutTicks = 1500)
    public static void sortButtonTogglesSpreading(GameTestHelper h) {
        build(h, "basic_enriching_factory");
        Player player = h.makeMockPlayer(GameType.SURVIVAL);
        MachineRackMenu[] menu = new MachineRackMenu[1];
        h.startSequence()
                .thenWaitUntil(() -> ready(h))
                .thenExecute(() -> {
                    menu[0] = new MachineRackMenu(0, player.getInventory(), rack(h));
                    h.assertTrue(menu[0].autoSort(), "the menu shows auto-sort off");
                    menu[0].clickMenuButton(player, MachineRackMenu.BUTTON_SORT);
                    h.assertTrue(!rack(h).autoSort() && !menu[0].autoSort(), "the Sort button did not turn auto-sort off");
                    rack(h).slots().setItem(MachineRackBlockEntity.FIRST_INPUT, new ItemStack(Items.IRON_ORE, 3));
                })
                .thenWaitUntil(() -> {
                    h.assertTrue(filledLanes(rack(h)) == 1, "with auto-sort off the ore moved to " + filledLanes(rack(h)) + " lanes");
                    h.assertTrue(count(rack(h), mek("dust_iron")) == 2, "dust " + count(rack(h), mek("dust_iron")));
                })
                .thenExecute(() -> {
                    h.assertTrue(rack(h).slots().getItem(MachineRackBlockEntity.FIRST_INPUT).getCount() == 2, "the lane's ore");
                    menu[0].clickMenuButton(player, MachineRackMenu.BUTTON_SORT);
                    h.assertTrue(rack(h).autoSort(), "the Sort button did not turn auto-sort on");
                })
                .thenWaitUntil(() -> h.assertTrue(filledLanes(rack(h)) == 2, "with auto-sort on the ore is in "
                        + filledLanes(rack(h)) + " lanes"))
                .thenWaitUntil(() -> h.assertTrue(count(rack(h), mek("dust_iron")) == 6, "dust " + count(rack(h), mek("dust_iron"))))
                .thenExecute(() -> {
                    // The setting is saved with the rack.
                    rack(h).setAutoSort(false);
                    var tag = rack(h).saveWithoutMetadata(h.getLevel().registryAccess());
                    rack(h).setAutoSort(true);
                    rack(h).loadWithComponents(tag, h.getLevel().registryAccess());
                    h.assertTrue(!rack(h).autoSort(), "auto-sort off was not saved");
                })
                .thenSucceed();
    }

    // ---- no dupe while a player moves things (CLAUDE.md rule 5) -------------------------------------

    /**
     * While an Advanced Enriching Factory works, a "player" moves stacks between its lanes, takes
     * ore and dust out, puts them back and toggles auto-sort, every tick for 600 ticks. Ore plus
     * half the dust (in the rack or held) never changes, and everything is enriched in the end.
     */
    @GameTest(template = "empty", templateNamespace = NS, batch = "factories18", timeoutTicks = 4000)
    public static void noDupeWhileLanesAreShuffled(GameTestHelper h) {
        build(h, "advanced_enriching_factory");
        Item dust = mek("dust_iron");
        int total = 40;
        Random random = new Random(18);
        List<ItemStack> held = new ArrayList<>();
        boolean[] shuffling = new boolean[1];
        boolean[] started = new boolean[1];
        int[] moves = new int[1];
        h.onEachTick(() -> {
            if (started[0] && h.getBlockEntity(RACK) instanceof MachineRackBlockEntity rack) {
                int ore = count(rack, Items.IRON_ORE) + held.stream().filter(s -> s.is(Items.IRON_ORE)).mapToInt(ItemStack::getCount).sum();
                int dusts = count(rack, dust) + held.stream().filter(s -> s.is(dust)).mapToInt(ItemStack::getCount).sum();
                if (ore + dusts / 2 != total || dusts % 2 != 0) {
                    throw new GameTestAssertException("ore " + ore + " + dust " + dusts + " / 2 != " + total);
                }
                if (shuffling[0]) {
                    shuffle(rack, random, held, dust);
                    moves[0]++;
                }
            }
        });
        h.startSequence()
                .thenWaitUntil(() -> ready(h))
                .thenExecute(() -> {
                    rack(h).slots().setItem(MachineRackBlockEntity.FIRST_INPUT, new ItemStack(Items.IRON_ORE, total));
                    started[0] = true;
                    shuffling[0] = true;
                })
                .thenIdle(600)
                .thenExecute(() -> {
                    shuffling[0] = false;
                    h.assertTrue(count(rack(h), dust) > 0 || held.stream().anyMatch(s -> s.is(dust)), "nothing was enriched");
                    rack(h).setAutoSort(true);
                    // Put back what is held: ore into the lanes, dust aside (counted with the rack's).
                    for (ItemStack s : held) {
                        if (s.is(Items.IRON_ORE)) {
                            ItemStack lane = rack(h).slots().getItem(MachineRackBlockEntity.FIRST_INPUT);
                            if (lane.isEmpty()) {
                                rack(h).slots().setItem(MachineRackBlockEntity.FIRST_INPUT, s.copy());
                            } else {
                                lane.grow(s.getCount());
                                rack(h).slots().setItem(MachineRackBlockEntity.FIRST_INPUT, lane);
                            }
                            s.setCount(0);
                        }
                    }
                    held.removeIf(ItemStack::isEmpty);
                })
                .thenWaitUntil(() -> {
                    int dusts = count(rack(h), dust) + held.stream().mapToInt(ItemStack::getCount).sum();
                    h.assertTrue(count(rack(h), Items.IRON_ORE) == 0 && dusts == 2 * total,
                            "ore " + count(rack(h), Items.IRON_ORE) + ", dust " + dusts);
                })
                .thenExecute(() -> h.assertTrue(moves[0] >= 600, "only " + moves[0] + " moves"))
                .thenSucceed();
    }

    /** One random player action on the rack's slots. */
    private static void shuffle(MachineRackBlockEntity rack, Random random, List<ItemStack> held, Item dust) {
        Container c = rack.slots();
        Layout l = rack.layout();
        int in = MachineRackBlockEntity.FIRST_INPUT + random.nextInt(l.inputSlots());
        int in2 = MachineRackBlockEntity.FIRST_INPUT + random.nextInt(l.inputSlots());
        int out = MachineRackBlockEntity.FIRST_OUTPUT + random.nextInt(l.outputSlots());
        int out2 = MachineRackBlockEntity.FIRST_OUTPUT + random.nextInt(l.outputSlots());
        switch (random.nextInt(6)) {
            case 0 -> { // swap two lanes' inputs
                ItemStack a = c.getItem(in).copy();
                c.setItem(in, c.getItem(in2).copy());
                c.setItem(in2, a);
            }
            case 1 -> { // take half a lane's input
                ItemStack s = c.getItem(in);
                if (!s.isEmpty()) {
                    held.add(c.removeItem(in, Math.max(1, s.getCount() / 2)));
                }
            }
            case 2 -> { // put something held back into an empty lane
                ItemStack back = held.stream().filter(s -> s.is(Items.IRON_ORE) && !s.isEmpty()).findFirst().orElse(null);
                if (back != null && c.getItem(in).isEmpty()) {
                    c.setItem(in, back.copy());
                    back.setCount(0);
                    held.removeIf(ItemStack::isEmpty);
                }
            }
            case 3 -> { // take dust out
                if (c.getItem(out).is(dust)) {
                    held.add(c.removeItem(out, c.getItem(out).getCount()));
                }
            }
            case 4 -> { // swap two output slots
                ItemStack a = c.getItem(out).copy();
                c.setItem(out, c.getItem(out2).copy());
                c.setItem(out2, a);
            }
            default -> rack.setAutoSort(!rack.autoSort());
        }
    }

    // ---- autocrafting on a factory ------------------------------------------------------------------

    /**
     * A pattern encoded for the plain Enrichment Chamber runs on an Ultimate Enriching Factory: the
     * factory is lent the whole batch and works it on all its lanes at once.
     */
    @GameTest(template = "empty", templateNamespace = NS, batch = "factories18_crafting", timeoutTicks = 2000)
    public static void patternsForTheMachineRunOnItsFactory(GameTestHelper h) {
        CraftingGameTests.build(h, true);
        BlockPos factory = CraftingGameTests.FURNACE;
        CraftingGameTests.machine(h, factory).slots().setItem(MachineRackBlockEntity.SERVER, server("ultimate_enriching_factory"));
        Item dust = mek("dust_iron");
        CraftingGameTests.addPatterns(h, EncodedPattern.processing(id("enrichment_chamber"), List.of(new ItemStack(Items.IRON_ORE)),
                List.of(new ItemStack(dust, 2)), null));
        CraftingGameTests.State st = new CraftingGameTests.State();
        long[] started = new long[1];
        CraftingGameTests.requestCraft(h, st, Map.of(Items.IRON_ORE, 9L), dust, 18)
                .thenExecute(() -> {
                    CraftingGameTests.start(h, st);
                    started[0] = h.getTick();
                })
                .thenWaitUntil(() -> h.assertTrue(CraftingGameTests.machine(h, factory).status() == MachineStatus.CRAFTING,
                        "the factory is " + CraftingGameTests.machine(h, factory).status()))
                .thenWaitUntil(() -> CraftingGameTests.noJobs(h))
                .thenWaitUntil(() -> CraftingGameTests.expectStored(h, st.probe, Map.of(dust, 18L)))
                .thenExecute(() -> {
                    long took = h.getTick() - started[0];
                    h.assertTrue(took < 3 * TICKS, "18 dust took " + took + " ticks: the lanes did not share the batch");
                    for (int i = MachineRackBlockEntity.FIRST_INPUT; i < MachineRackBlockEntity.SLOTS; i++) {
                        h.assertTrue(CraftingGameTests.machine(h, factory).slots().getItem(i).isEmpty(),
                                "the lent factory got items in slot " + i);
                    }
                    CraftingGameTests.removePlayer(h, st.player);
                })
                .thenSucceed();
    }

    // ---- factories in a Parallel group (DESIGN.md §7.5, §7.8) ----------------------------------------

    private static final BlockPos RACK2 = RACK.east();

    /** Two racks in one Parallel group, linked through the Network Tool's rule (same type family). */
    private static void buildPair(GameTestHelper h, String first, String second) {
        h.setBlock(CONTROLLER, RackmountBlocks.CONTROLLER.get());
        h.setBlock(RACK, RackmountBlocks.MACHINE_RACK.get());
        h.setBlock(RACK2, RackmountBlocks.MACHINE_RACK.get());
        RuntimeGameTests.powerEachTick(h, CONTROLLER);
        rack(h).slots().setItem(MachineRackBlockEntity.SERVER, server(first));
        rack2(h).slots().setItem(MachineRackBlockEntity.SERVER, server(second));
    }

    private static MachineRackBlockEntity rack2(GameTestHelper h) {
        return h.getBlockEntity(RACK2);
    }

    private static void readyPair(GameTestHelper h) {
        h.assertTrue(NetworkManager.get(h.getLevel()).power(h.absolutePos(CONTROLLER)).map(p -> p.online()).orElse(false),
                "network not online yet");
        h.assertTrue(NetworkManager.get(h.getLevel()).machineCount(h.absolutePos(CONTROLLER)).orElse(0) == 2,
                "machine racks not registered yet");
    }

    private static void group(GameTestHelper h) {
        NetworkKey key = NetworkManager.get(h.getLevel()).keyAt(h.absolutePos(CONTROLLER)).orElseThrow();
        var error = new GroupEditor(h.getLevel(), key).link(h.absolutePos(RACK), h.absolutePos(RACK2));
        h.assertTrue(error.isEmpty(), "link refused: " + error);
        var g = MachineGroups.get(h.getLevel().getServer()).groupOf(key, h.absolutePos(RACK)).orElseThrow();
        h.assertTrue(g.mode() == MachineGroup.Mode.PARALLEL, "the racks make a " + g.mode() + " group");
    }

    private static int dust(GameTestHelper h) {
        return count(rack(h), mek("dust_iron")) + count(rack2(h), mek("dust_iron"));
    }

    /**
     * Two Basic Enriching Factories in a Parallel group: six ores put in one lane are spread over
     * both factories' six lanes (auto-sort) and enriched together, about one operation's time.
     */
    @GameTest(template = "empty", templateNamespace = NS, batch = "factories18", timeoutTicks = 1500)
    public static void groupedFactoriesSpreadOverEachOther(GameTestHelper h) {
        buildPair(h, "basic_enriching_factory", "basic_enriching_factory");
        long[] started = new long[1];
        h.startSequence()
                .thenWaitUntil(() -> readyPair(h))
                .thenExecute(() -> {
                    group(h);
                    rack(h).slots().setItem(MachineRackBlockEntity.FIRST_INPUT, new ItemStack(Items.IRON_ORE, 6));
                    started[0] = h.getTick();
                })
                .thenWaitUntil(() -> h.assertTrue(filledLanes(rack(h)) == 3 && filledLanes(rack2(h)) == 3,
                        "ore in " + filledLanes(rack(h)) + " + " + filledLanes(rack2(h)) + " lanes"))
                .thenWaitUntil(() -> h.assertTrue(dust(h) == 12, "dust " + dust(h)))
                .thenExecute(() -> {
                    long took = h.getTick() - started[0];
                    h.assertTrue(took < 2 * TICKS, "6 ores took " + took + " ticks");
                    h.assertTrue(count(rack(h), mek("dust_iron")) == 6 && count(rack2(h), mek("dust_iron")) == 6,
                            "each factory's lanes put their dust in their own outputs");
                })
                .thenSucceed();
    }

    /**
     * With auto-sort off, a grouped factory's idle lanes run what the other member holds, taking it
     * from there: six ores in one lane of one factory are done in two rounds, not six.
     */
    @GameTest(template = "empty", templateNamespace = NS, batch = "factories18", timeoutTicks = 2000)
    public static void groupedFactoriesBorrowWithoutSorting(GameTestHelper h) {
        buildPair(h, "basic_enriching_factory", "basic_enriching_factory");
        long[] started = new long[1];
        h.startSequence()
                .thenWaitUntil(() -> readyPair(h))
                .thenExecute(() -> {
                    rack(h).setAutoSort(false);
                    rack2(h).setAutoSort(false);
                    group(h);
                    rack(h).slots().setItem(MachineRackBlockEntity.FIRST_INPUT, new ItemStack(Items.IRON_ORE, 6));
                    started[0] = h.getTick();
                })
                .thenWaitUntil(() -> {
                    int running = 0;
                    for (int lane = 0; lane < 3; lane++) {
                        running += rack2(h).laneProgress(lane) > 0 ? 1 : 0;
                    }
                    h.assertTrue(running == 3, "the other factory runs " + running + " lanes");
                })
                .thenWaitUntil(() -> h.assertTrue(dust(h) == 12, "dust " + dust(h)))
                .thenExecute(() -> {
                    long took = h.getTick() - started[0];
                    h.assertTrue(took < 4 * TICKS, "6 ores took " + took + " ticks");
                    h.assertTrue(filledLanes(rack2(h)) == 0, "items were moved with auto-sort off");
                    h.assertTrue(count(rack2(h), mek("dust_iron")) > 0, "the other factory did no work");
                })
                .thenSucceed();
    }

    /**
     * A factory and its plain machine make a Parallel group (they run the same recipes): the plain
     * Enrichment Chamber works ores from the factory's lanes, and a Crusher cannot join.
     */
    @GameTest(template = "empty", templateNamespace = NS, batch = "factories18", timeoutTicks = 2000)
    public static void factoryAndItsMachineGroupTogether(GameTestHelper h) {
        buildPair(h, "advanced_enriching_factory", "enrichment_chamber");
        h.startSequence()
                .thenWaitUntil(() -> readyPair(h))
                .thenExecute(() -> {
                    group(h);
                    rack(h).slots().setItem(MachineRackBlockEntity.FIRST_INPUT, new ItemStack(Items.IRON_ORE, 12));
                })
                .thenWaitUntil(() -> h.assertTrue(rack2(h).progress() > 0, "the chamber is " + rack2(h).status()))
                .thenWaitUntil(() -> h.assertTrue(dust(h) == 24, "dust " + dust(h)))
                .thenExecute(() -> {
                    h.assertTrue(count(rack2(h), mek("dust_iron")) > 0, "the chamber did no work");
                    h.assertTrue(count(rack(h), Items.IRON_ORE) + count(rack2(h), Items.IRON_ORE) == 0, "ore left");
                    // A Crusher runs other recipes: a group of it and the factory is refused.
                    rack2(h).slots().setItem(MachineRackBlockEntity.SERVER, server("crusher"));
                    NetworkKey key = NetworkManager.get(h.getLevel()).keyAt(h.absolutePos(CONTROLLER)).orElseThrow();
                    var g = MachineGroups.get(h.getLevel().getServer()).groupOf(key, h.absolutePos(RACK)).orElseThrow();
                    h.assertTrue(!g.problems(p -> dev.rackmount.data.ServerType.parallelKey(
                            ((MachineRackBlockEntity) h.getLevel().getBlockEntity(p)).typeId().orElse(null)), 16).isEmpty(),
                            "a factory and a crusher make a valid Parallel group");
                })
                .thenWaitUntil(() -> h.assertTrue(rack(h).status() == MachineStatus.BAD_GROUP,
                        "the factory is " + rack(h).status()))
                .thenSucceed();
    }

    /**
     * The shuffle of {@link #noDupeWhileLanesAreShuffled} on two grouped factories at once (items move
     * between them by sorting and by lanes running the other's items): ore plus half the dust in both
     * racks and in hand never changes, and everything is enriched in the end.
     */
    @GameTest(template = "empty", templateNamespace = NS, batch = "factories18", timeoutTicks = 4000)
    public static void noDupeInAGroupOfFactories(GameTestHelper h) {
        buildPair(h, "advanced_enriching_factory", "basic_enriching_factory");
        Item dust = mek("dust_iron");
        int total = 40;
        Random random = new Random(1818);
        List<ItemStack> held = new ArrayList<>();
        boolean[] started = new boolean[1];
        boolean[] shuffling = new boolean[1];
        h.onEachTick(() -> {
            if (started[0] && h.getBlockEntity(RACK) instanceof MachineRackBlockEntity a
                    && h.getBlockEntity(RACK2) instanceof MachineRackBlockEntity b) {
                int ore = count(a, Items.IRON_ORE) + count(b, Items.IRON_ORE)
                        + held.stream().filter(st -> st.is(Items.IRON_ORE)).mapToInt(ItemStack::getCount).sum();
                int dusts = count(a, dust) + count(b, dust) + held.stream().filter(st -> st.is(dust)).mapToInt(ItemStack::getCount).sum();
                if (ore + dusts / 2 != total || dusts % 2 != 0) {
                    throw new GameTestAssertException("ore " + ore + " + dust " + dusts + " / 2 != " + total);
                }
                if (shuffling[0]) {
                    shuffle(random.nextBoolean() ? a : b, random, held, dust);
                }
            }
        });
        h.startSequence()
                .thenWaitUntil(() -> readyPair(h))
                .thenExecute(() -> {
                    group(h);
                    rack(h).slots().setItem(MachineRackBlockEntity.FIRST_INPUT, new ItemStack(Items.IRON_ORE, total));
                    started[0] = true;
                    shuffling[0] = true;
                })
                .thenIdle(600)
                .thenExecute(() -> {
                    shuffling[0] = false;
                    rack(h).setAutoSort(true);
                    rack2(h).setAutoSort(true);
                    int ore = 0;
                    for (ItemStack st : held) {
                        if (st.is(Items.IRON_ORE)) {
                            ore += st.getCount();
                            st.setCount(0);
                        }
                    }
                    held.removeIf(ItemStack::isEmpty);
                    if (ore > 0) {
                        // Into an empty lane of either rack (one always has one: a rack has more lanes than stacks here).
                        for (MachineRackBlockEntity r : List.of(rack(h), rack2(h))) {
                            for (int lane = 0; lane < r.layout().lanes() && ore > 0; lane++) {
                                ItemStack in = r.slots().getItem(MachineRackBlockEntity.FIRST_INPUT + lane);
                                if (in.isEmpty() || in.is(Items.IRON_ORE)) {
                                    int put = Math.min(ore, 64 - in.getCount());
                                    r.slots().setItem(MachineRackBlockEntity.FIRST_INPUT + lane, new ItemStack(Items.IRON_ORE, in.getCount() + put));
                                    ore -= put;
                                }
                            }
                        }
                        h.assertTrue(ore == 0, "no room to put the ore back");
                    }
                })
                .thenWaitUntil(() -> {
                    int dusts = dust(h) + held.stream().mapToInt(ItemStack::getCount).sum();
                    int ore = count(rack(h), Items.IRON_ORE) + count(rack2(h), Items.IRON_ORE);
                    h.assertTrue(ore == 0 && dusts == 2 * total, "ore " + ore + ", dust " + dusts);
                })
                .thenSucceed();
    }
}
