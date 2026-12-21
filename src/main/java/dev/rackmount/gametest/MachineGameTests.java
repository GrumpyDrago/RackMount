package dev.rackmount.gametest;

import dev.rackmount.Rackmount;
import dev.rackmount.content.RackmountBlocks;
import dev.rackmount.content.RackmountItems;
import dev.rackmount.content.blockentity.MachineRackBlockEntity;
import dev.rackmount.content.blockentity.MachineStatus;
import dev.rackmount.content.item.MachineServerItem;
import dev.rackmount.core.processing.MachineGroup;
import dev.rackmount.data.ServerTypes;
import dev.rackmount.storage.ItemKey;
import dev.rackmount.world.GroupEditor;
import dev.rackmount.world.MachineGroups;
import dev.rackmount.world.NetworkKey;
import dev.rackmount.world.NetworkManager;
import java.util.Optional;
import java.util.Random;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * Phase 6 acceptance tests (DESIGN.md §15): a Furnace server smelts at the recipe's rate, Parallel
 * and Chain groups, a datapack reload while machines run; plus sleep, unknown types, group rules
 * and a dupe test of the machine item path (CLAUDE.md rule 5).
 *
 * <p>Racks stand in a row east of the Controller. Times use the built-in server types: a furnace
 * takes the recipe's 200 ticks per item, a stonecutter 20.
 */
@GameTestHolder(Rackmount.MOD_ID)
@PrefixGameTestTemplate(false)
public final class MachineGameTests {

    private static final BlockPos CONTROLLER = new BlockPos(1, 1, 1);
    private static final ResourceLocation FURNACE = ResourceLocation.fromNamespaceAndPath(Rackmount.MOD_ID, "furnace");
    private static final ResourceLocation STONECUTTER = ResourceLocation.fromNamespaceAndPath(Rackmount.MOD_ID, "stonecutter");
    /** Latency allowed between the network finishing an operation and the slots showing it. */
    private static final int SLACK = 12;

    private MachineGameTests() {
    }

    // ---- helpers ---------------------------------------------------------------------------------

    /** Controller plus {@code racks} Machine Racks east of it, powered every tick. */
    private static void build(GameTestHelper h, int racks) {
        h.setBlock(CONTROLLER, RackmountBlocks.CONTROLLER.get());
        for (int i = 1; i <= racks; i++) {
            h.setBlock(rackPos(i), RackmountBlocks.MACHINE_RACK.get());
        }
        RuntimeGameTests.powerEachTick(h, CONTROLLER);
    }

    private static BlockPos rackPos(int i) {
        return CONTROLLER.east(i);
    }

    private static MachineRackBlockEntity rack(GameTestHelper h, int i) {
        return h.getBlockEntity(rackPos(i));
    }

    private static ItemStack server(ResourceLocation type) {
        return MachineServerItem.of(RackmountItems.MACHINE_SERVER.get(), type);
    }

    private static void online(GameTestHelper h) {
        h.assertTrue(NetworkManager.get(h.getLevel()).power(h.absolutePos(CONTROLLER)).map(p -> p.online()).orElse(false),
                "network not online yet");
    }

    private static void machines(GameTestHelper h, int n) {
        int known = NetworkManager.get(h.getLevel()).machineCount(h.absolutePos(CONTROLLER)).orElse(-1);
        h.assertTrue(known == n, "network knows " + known + " Machine Racks, expected " + n);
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

    private static int count(GameTestHelper h, int racks, Item item) {
        int n = 0;
        for (int i = 1; i <= racks; i++) {
            n += count(rack(h, i), item);
        }
        return n;
    }

    private static void expectCount(GameTestHelper h, int racks, Item item, int expected, String when) {
        int n = count(h, racks, item);
        if (n != expected) {
            throw new GameTestAssertException(when + ": " + n + " " + item + ", expected " + expected);
        }
    }

    private static void status(GameTestHelper h, int i, MachineStatus expected) {
        MachineStatus s = rack(h, i).status();
        h.assertTrue(s == expected, "rack " + i + " is " + s + ", expected " + expected);
    }

    private static GroupEditor editor(GameTestHelper h) {
        NetworkKey key = NetworkManager.get(h.getLevel()).keyAt(h.absolutePos(CONTROLLER))
                .orElseThrow(() -> new GameTestAssertException("no network key"));
        return new GroupEditor(h.getLevel(), key);
    }

    private static Optional<MachineGroup<BlockPos, ItemKey>> groupOf(GameTestHelper h, int i) {
        GroupEditor e = editor(h);
        return MachineGroups.get(h.getLevel().getServer()).groupOf(e.key(), h.absolutePos(rackPos(i)));
    }

    private static void ok(Optional<?> error, String what) {
        if (error.isPresent()) {
            throw new GameTestAssertException(what + " refused: " + error.get());
        }
    }

    private static ItemKey key(Item item) {
        return new ItemKey(item, DataComponentPatch.EMPTY);
    }

    // ---- acceptance: a furnace server smelts at the expected rate --------------------------------

    @GameTest(template = "empty", batch = "machines6", timeoutTicks = 1200)
    public static void furnaceServerSmeltsAtRecipeRate(GameTestHelper h) {
        build(h, 1);
        long[] start = new long[1];
        h.startSequence()
                .thenWaitUntil(() -> online(h))
                .thenWaitUntil(() -> machines(h, 1))
                .thenExecute(() -> {
                    h.assertTrue(ServerTypes.get(FURNACE).isPresent(), "built-in furnace type not loaded");
                    rack(h, 1).slots().setItem(MachineRackBlockEntity.SERVER, server(FURNACE));
                    rack(h, 1).slots().setItem(MachineRackBlockEntity.FIRST_INPUT, new ItemStack(Items.COBBLESTONE, 3));
                    start[0] = h.getTick();
                })
                .thenWaitUntil(() -> status(h, 1, MachineStatus.RUNNING))
                // 200 ticks per item: none before 200, one by 200 + slack, two by 400 + slack.
                .thenWaitUntil(() -> h.assertTrue(h.getTick() - start[0] >= 200 - SLACK, "waiting"))
                .thenExecute(() -> expectCount(h, 1, Items.STONE, 0, "before 200 ticks"))
                .thenWaitUntil(() -> h.assertTrue(h.getTick() - start[0] >= 200 + SLACK, "waiting"))
                .thenExecute(() -> expectCount(h, 1, Items.STONE, 1, "after 200 ticks"))
                .thenWaitUntil(() -> h.assertTrue(h.getTick() - start[0] >= 400 - SLACK, "waiting"))
                .thenExecute(() -> expectCount(h, 1, Items.STONE, 1, "before 400 ticks"))
                .thenWaitUntil(() -> h.assertTrue(h.getTick() - start[0] >= 600 + SLACK, "waiting"))
                .thenExecute(() -> {
                    expectCount(h, 1, Items.STONE, 3, "after 600 ticks");
                    expectCount(h, 1, Items.COBBLESTONE, 0, "after 600 ticks");
                })
                .thenWaitUntil(() -> status(h, 1, MachineStatus.IDLE))
                .thenSucceed();
    }

    // ---- acceptance: Parallel --------------------------------------------------------------------

    /** Two furnaces in a Parallel group share one rack's inputs and smelt twice as fast. */
    @GameTest(template = "empty", batch = "machines6", timeoutTicks = 1200)
    public static void parallelGroupDoublesThroughput(GameTestHelper h) {
        build(h, 2);
        long[] start = new long[1];
        h.startSequence()
                .thenWaitUntil(() -> online(h))
                .thenWaitUntil(() -> machines(h, 2))
                .thenExecute(() -> {
                    rack(h, 1).slots().setItem(MachineRackBlockEntity.SERVER, server(FURNACE));
                    rack(h, 2).slots().setItem(MachineRackBlockEntity.SERVER, server(FURNACE));
                    ok(editor(h).link(h.absolutePos(rackPos(1)), h.absolutePos(rackPos(2))), "link");
                    MachineGroup<BlockPos, ItemKey> g = groupOf(h, 1).orElseThrow(() -> new GameTestAssertException("no group"));
                    h.assertTrue(g.mode() == MachineGroup.Mode.PARALLEL, "same types should make a Parallel group");
                    h.assertTrue(g.members().size() == 2, "group has " + g.members().size() + " members");
                    rack(h, 1).slots().setItem(MachineRackBlockEntity.FIRST_INPUT, new ItemStack(Items.COBBLESTONE, 4));
                    start[0] = h.getTick();
                })
                .thenWaitUntil(() -> {
                    status(h, 1, MachineStatus.RUNNING);
                    status(h, 2, MachineStatus.RUNNING);
                })
                .thenWaitUntil(() -> h.assertTrue(h.getTick() - start[0] >= 200 + SLACK, "waiting"))
                .thenExecute(() -> expectCount(h, 2, Items.STONE, 2, "two furnaces after 200 ticks"))
                .thenWaitUntil(() -> h.assertTrue(h.getTick() - start[0] >= 400 + SLACK, "waiting"))
                .thenExecute(() -> {
                    expectCount(h, 2, Items.STONE, 4, "two furnaces after 400 ticks");
                    expectCount(h, 2, Items.COBBLESTONE, 0, "two furnaces after 400 ticks");
                })
                .thenSucceed();
    }

    /** A Machine Rack's chemical tank (DESIGN.md §12) is saved with the rack, Mekanism or not. */
    @GameTest(template = "empty", batch = "machines6")
    public static void chemicalTankIsSaved(GameTestHelper h) {
        h.setBlock(rackPos(1), RackmountBlocks.MACHINE_RACK.get()); // no network: nothing touches the tank
        MachineRackBlockEntity rack = rack(h, 1);
        dev.rackmount.storage.ChemicalKey gas = dev.rackmount.storage.ChemicalKey.of("rackmount:test_gas");
        rack.setTank(gas, 4_321);
        var registries = h.getLevel().registryAccess();
        var loaded = net.minecraft.world.level.block.entity.BlockEntity.loadStatic(rack.getBlockPos(), rack.getBlockState(),
                rack.saveWithFullMetadata(registries), registries);
        if (!(loaded instanceof MachineRackBlockEntity copy)) {
            throw new GameTestAssertException("did not load");
        }
        h.assertTrue(copy.tankKey().equals(Optional.of(gas)) && copy.tankAmount() == 4_321,
                "tank " + copy.tankKey() + " " + copy.tankAmount());
        h.assertTrue(copy.takeTank().equals(java.util.Map.of(gas, 4_321L)) && copy.tankAmount() == 0, "takeTank");
        h.succeed();
    }

    // ---- acceptance: Chain -----------------------------------------------------------------------

    /** Furnace → two stonecutters: the stone is shared round-robin and cut into bricks. */
    @GameTest(template = "empty", batch = "machines6", timeoutTicks = 1200)
    public static void chainRoutesOutputsRoundRobin(GameTestHelper h) {
        build(h, 3);
        h.startSequence()
                .thenWaitUntil(() -> online(h))
                .thenWaitUntil(() -> machines(h, 3))
                .thenExecute(() -> {
                    rack(h, 1).slots().setItem(MachineRackBlockEntity.SERVER, server(FURNACE));
                    for (int i = 2; i <= 3; i++) {
                        rack(h, i).slots().setItem(MachineRackBlockEntity.SERVER, server(STONECUTTER));
                        rack(h, i).setSelected(Items.STONE_BRICKS);
                    }
                    GroupEditor e = editor(h);
                    BlockPos a = h.absolutePos(rackPos(1));
                    ok(e.link(a, h.absolutePos(rackPos(2))), "link 1→2");
                    ok(e.link(a, h.absolutePos(rackPos(3))), "link 1→3");
                    MachineGroup<BlockPos, ItemKey> g = groupOf(h, 1).orElseThrow(() -> new GameTestAssertException("no group"));
                    h.assertTrue(g.mode() == MachineGroup.Mode.CHAIN, "mixed types should make a Chain");
                    h.assertTrue(g.edges().size() == 2, "chain has " + g.edges().size() + " edges");
                    rack(h, 1).slots().setItem(MachineRackBlockEntity.FIRST_INPUT, new ItemStack(Items.COBBLESTONE, 4));
                })
                .thenWaitUntil(() -> expectCount(h, 3, Items.STONE_BRICKS, 4, "chain"))
                .thenExecute(() -> {
                    expectCount(h, 3, Items.STONE, 0, "chain");
                    expectCount(h, 3, Items.COBBLESTONE, 0, "chain");
                    h.assertTrue(count(rack(h, 2), Items.STONE_BRICKS) == 2 && count(rack(h, 3), Items.STONE_BRICKS) == 2,
                            "round-robin should split 2/2, got " + count(rack(h, 2), Items.STONE_BRICKS)
                                    + "/" + count(rack(h, 3), Items.STONE_BRICKS));
                })
                .thenSucceed();
    }

    /** An edge's filter: only the edge whose filter takes stone gets it. */
    @GameTest(template = "empty", batch = "machines6", timeoutTicks = 1000)
    public static void chainEdgeFilterChoosesTarget(GameTestHelper h) {
        build(h, 3);
        h.startSequence()
                .thenWaitUntil(() -> online(h))
                .thenWaitUntil(() -> machines(h, 3))
                .thenExecute(() -> {
                    rack(h, 1).slots().setItem(MachineRackBlockEntity.SERVER, server(FURNACE));
                    for (int i = 2; i <= 3; i++) {
                        rack(h, i).slots().setItem(MachineRackBlockEntity.SERVER, server(STONECUTTER));
                        rack(h, i).setSelected(Items.STONE_BRICKS);
                    }
                    GroupEditor e = editor(h);
                    BlockPos a = h.absolutePos(rackPos(1));
                    BlockPos b = h.absolutePos(rackPos(2));
                    BlockPos c = h.absolutePos(rackPos(3));
                    ok(e.link(a, b), "link 1→2");
                    ok(e.link(a, c), "link 1→3");
                    int id = groupOf(h, 1).orElseThrow().id();
                    ok(e.setFilter(id, a, b, Optional.of(key(Items.DIRT))), "filter 1→2");
                    ok(e.setFilter(id, a, c, Optional.of(key(Items.STONE))), "filter 1→3");
                    rack(h, 1).slots().setItem(MachineRackBlockEntity.FIRST_INPUT, new ItemStack(Items.COBBLESTONE, 2));
                })
                .thenWaitUntil(() -> expectCount(h, 3, Items.STONE_BRICKS, 2, "filtered chain"))
                .thenExecute(() -> h.assertTrue(count(rack(h, 2), Items.STONE_BRICKS) == 0
                        && count(rack(h, 3), Items.STONE_BRICKS) == 2, "the dirt-only edge got stone"))
                .thenSucceed();
    }

    /** Group rules: a Chain may not loop, a Parallel group may not mix types. */
    @GameTest(template = "empty", batch = "machines6", timeoutTicks = 400)
    public static void groupRulesAreEnforced(GameTestHelper h) {
        build(h, 3);
        h.startSequence()
                .thenWaitUntil(() -> online(h))
                .thenWaitUntil(() -> machines(h, 3))
                .thenExecute(() -> {
                    rack(h, 1).slots().setItem(MachineRackBlockEntity.SERVER, server(FURNACE));
                    rack(h, 2).slots().setItem(MachineRackBlockEntity.SERVER, server(STONECUTTER));
                    rack(h, 3).slots().setItem(MachineRackBlockEntity.SERVER, server(FURNACE));
                    GroupEditor e = editor(h);
                    BlockPos a = h.absolutePos(rackPos(1));
                    BlockPos b = h.absolutePos(rackPos(2));
                    BlockPos c = h.absolutePos(rackPos(3));
                    ok(e.link(a, b), "link 1→2");
                    ok(e.link(b, c), "link 2→3");
                    h.assertTrue(e.link(c, a).isPresent(), "a loop 3→1 was accepted");
                    h.assertTrue(e.link(a, a).isPresent(), "a self edge was accepted");
                    int id = groupOf(h, 1).orElseThrow().id();
                    h.assertTrue(e.setMode(id, MachineGroup.Mode.PARALLEL).isPresent(),
                            "a Parallel group of furnaces and a stonecutter was accepted");
                    h.assertTrue(groupOf(h, 1).orElseThrow().mode() == MachineGroup.Mode.CHAIN, "mode changed anyway");
                    ok(e.removeMember(b), "remove");
                    h.assertTrue(groupOf(h, 2).isEmpty(), "rack 2 still grouped");
                })
                .thenSucceed();
    }

    // ---- acceptance: reload datapacks safely -----------------------------------------------------

    @GameTest(template = "empty", batch = "machines6", timeoutTicks = 1600)
    public static void datapackReloadWhileRunning(GameTestHelper h) {
        build(h, 1);
        int total = 3;
        boolean[] reloaded = new boolean[1];
        int[] versionBefore = new int[1];
        h.onEachTick(() -> {
            if (h.getBlockEntity(rackPos(1)) instanceof MachineRackBlockEntity r) {
                int n = count(r, Items.COBBLESTONE) + count(r, Items.STONE);
                if (n != total && n != 0) {
                    throw new GameTestAssertException("items not conserved across the reload: " + n);
                }
            }
        });
        h.startSequence()
                .thenWaitUntil(() -> online(h))
                .thenWaitUntil(() -> machines(h, 1))
                .thenExecute(() -> {
                    rack(h, 1).slots().setItem(MachineRackBlockEntity.SERVER, server(FURNACE));
                    rack(h, 1).slots().setItem(MachineRackBlockEntity.FIRST_INPUT, new ItemStack(Items.COBBLESTONE, total));
                })
                .thenWaitUntil(() -> expectCount(h, 1, Items.STONE, 1, "before the reload"))
                .thenExecute(() -> {
                    var server = h.getLevel().getServer();
                    versionBefore[0] = ServerTypes.version();
                    server.reloadResources(server.getPackRepository().getSelectedIds())
                            .thenRun(() -> reloaded[0] = true);
                })
                .thenWaitUntil(() -> h.assertTrue(reloaded[0], "reload not finished"))
                .thenExecute(() -> {
                    h.assertTrue(ServerTypes.version() != versionBefore[0], "server types were not reloaded");
                    h.assertTrue(ServerTypes.get(FURNACE).isPresent(), "furnace type lost in the reload");
                })
                .thenWaitUntil(() -> expectCount(h, 1, Items.STONE, total, "after the reload"))
                .thenSucceed();
    }

    // ---- sleep, unknown types --------------------------------------------------------------------

    /** An idle rack falls asleep, then wakes (taking the wake time) when work arrives. */
    @GameTest(template = "empty", batch = "machines6", timeoutTicks = 2400)
    public static void idleRackSleepsAndWakes(GameTestHelper h) {
        build(h, 1);
        h.startSequence()
                .thenWaitUntil(() -> online(h))
                .thenWaitUntil(() -> machines(h, 1))
                .thenExecute(() -> rack(h, 1).slots().setItem(MachineRackBlockEntity.SERVER, server(STONECUTTER)))
                .thenWaitUntil(() -> status(h, 1, MachineStatus.IDLE))
                .thenWaitUntil(() -> status(h, 1, MachineStatus.SLEEPING))
                .thenExecute(() -> {
                    rack(h, 1).setSelected(Items.STONE_BRICKS);
                    rack(h, 1).slots().setItem(MachineRackBlockEntity.FIRST_INPUT, new ItemStack(Items.STONE, 2));
                })
                .thenWaitUntil(() -> status(h, 1, MachineStatus.WAKING))
                .thenWaitUntil(() -> expectCount(h, 1, Items.STONE_BRICKS, 2, "after waking"))
                // Always ready: never sleeps.
                .thenExecute(() -> rack(h, 1).setAutoSleep(false))
                .thenIdle(700)
                .thenExecute(() -> status(h, 1, MachineStatus.IDLE))
                .thenSucceed();
    }

    @GameTest(template = "empty", batch = "machines6", timeoutTicks = 400)
    public static void unknownServerTypeDoesNothing(GameTestHelper h) {
        build(h, 1);
        h.startSequence()
                .thenWaitUntil(() -> online(h))
                .thenWaitUntil(() -> machines(h, 1))
                .thenExecute(() -> {
                    rack(h, 1).slots().setItem(MachineRackBlockEntity.SERVER, server(ResourceLocation.fromNamespaceAndPath(Rackmount.MOD_ID, "no_such_type")));
                    rack(h, 1).slots().setItem(MachineRackBlockEntity.FIRST_INPUT, new ItemStack(Items.COBBLESTONE, 2));
                })
                .thenWaitUntil(() -> status(h, 1, MachineStatus.UNKNOWN_TYPE))
                .thenIdle(40)
                .thenExecute(() -> expectCount(h, 1, Items.COBBLESTONE, 2, "unknown type"))
                .thenExecute(() -> rack(h, 1).slots().setItem(MachineRackBlockEntity.SERVER, ItemStack.EMPTY))
                .thenWaitUntil(() -> status(h, 1, MachineStatus.NO_SERVER))
                .thenSucceed();
    }

    // ---- dupe test (CLAUDE.md rule 5) ------------------------------------------------------------

    /**
     * A player keeps moving cobblestone in and out of a stonecutter Chain while it runs: with a
     * 1-to-1 recipe the number of cobblestone + stairs (in the racks or held aside) never changes.
     */
    @GameTest(template = "empty", batch = "machines6", timeoutTicks = 1600)
    public static void noDupeWhileSlotsChange(GameTestHelper h) {
        build(h, 2);
        int total = 48;
        int[] aside = new int[1];
        int[] stairsTaken = new int[1];
        boolean[] started = new boolean[1];
        Random random = new Random(6);
        h.onEachTick(() -> {
            if (!started[0]) {
                return;
            }
            // Random player-like moves on rack 1's inputs.
            Container c = rack(h, 1).slots();
            int slot = MachineRackBlockEntity.FIRST_INPUT + random.nextInt(rack(h, 1).layout().inputs());
            switch (random.nextInt(4)) {
                case 0 -> { // take some out
                    ItemStack s = c.getItem(slot);
                    if (s.is(Items.COBBLESTONE) && !s.isEmpty()) {
                        int n = 1 + random.nextInt(s.getCount());
                        c.removeItem(slot, n);
                        aside[0] += n;
                    }
                }
                case 1 -> { // put some back
                    ItemStack s = c.getItem(slot);
                    if (aside[0] > 0 && (s.isEmpty() || s.is(Items.COBBLESTONE))) {
                        int n = Math.min(aside[0], 1 + random.nextInt(8));
                        c.setItem(slot, new ItemStack(Items.COBBLESTONE, s.getCount() + n));
                        aside[0] -= n;
                    }
                }
                case 2 -> { // move between input slots
                    int other = MachineRackBlockEntity.FIRST_INPUT + random.nextInt(rack(h, 1).layout().inputs());
                    if (other != slot && c.getItem(other).isEmpty()) {
                        c.setItem(other, c.getItem(slot).copy());
                        c.setItem(slot, ItemStack.EMPTY);
                    }
                }
                default -> { // take finished stairs out of either rack
                    MachineRackBlockEntity from = rack(h, 1 + random.nextInt(2));
                    Container out = from.slots();
                    int o = MachineRackBlockEntity.FIRST_OUTPUT + random.nextInt(from.layout().outputs());
                    if (out.getItem(o).is(Items.COBBLESTONE_STAIRS)) {
                        stairsTaken[0] += out.removeItem(o, out.getItem(o).getCount()).getCount();
                    }
                }
            }
            int n = count(h, 2, Items.COBBLESTONE) + count(h, 2, Items.COBBLESTONE_STAIRS) + aside[0] + stairsTaken[0];
            if (n != total) {
                throw new GameTestAssertException("items not conserved: " + n + " of " + total);
            }
        });
        h.startSequence()
                .thenWaitUntil(() -> online(h))
                .thenWaitUntil(() -> machines(h, 2))
                .thenExecute(() -> {
                    // Two parallel stonecutters sharing rack 1's slots: both apply operations on the same items.
                    for (int i = 1; i <= 2; i++) {
                        rack(h, i).slots().setItem(MachineRackBlockEntity.SERVER, server(STONECUTTER));
                        rack(h, i).setSelected(Items.COBBLESTONE_STAIRS);
                    }
                    ok(editor(h).link(h.absolutePos(rackPos(1)), h.absolutePos(rackPos(2))), "link");
                    rack(h, 1).slots().setItem(MachineRackBlockEntity.FIRST_INPUT, new ItemStack(Items.COBBLESTONE, total));
                    started[0] = true;
                })
                .thenIdle(600)
                .thenExecute(() -> {
                    // Put everything back and let it finish.
                    started[0] = false;
                    if (aside[0] > 0) {
                        rack(h, 1).slots().setItem(MachineRackBlockEntity.FIRST_INPUT,
                                new ItemStack(Items.COBBLESTONE, aside[0] + count(rack(h, 1).slots().getItem(MachineRackBlockEntity.FIRST_INPUT))));
                        aside[0] = 0;
                    }
                })
                .thenWaitUntil(() -> expectCount(h, 2, Items.COBBLESTONE_STAIRS, total - stairsTaken[0], "after the dupe run"))
                .thenExecute(() -> expectCount(h, 2, Items.COBBLESTONE, 0, "after the dupe run"))
                .thenSucceed();
    }

    private static int count(ItemStack s) {
        return s.is(Items.COBBLESTONE) ? s.getCount() : 0;
    }
}
