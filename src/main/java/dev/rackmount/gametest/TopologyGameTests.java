package dev.rackmount.gametest;

import dev.rackmount.Rackmount;
import dev.rackmount.config.RackmountConfig;
import dev.rackmount.content.RackmountBlocks;
import dev.rackmount.content.block.ControllerBlock;
import dev.rackmount.content.block.ControllerStatus;
import dev.rackmount.core.network.NetworkIndex;
import dev.rackmount.core.network.NodeColor;
import dev.rackmount.core.network.Topology;
import dev.rackmount.world.NetworkManager;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * Phase 2 acceptance tests (DESIGN.md §15): a network forms, two controllers conflict, colored
 * cables isolate, and the debounce coalesces rebuilds. Run with {@code gradlew runGameTestServer}.
 */
@GameTestHolder(Rackmount.MOD_ID)
@PrefixGameTestTemplate(false)
public final class TopologyGameTests {

    private static final String EMPTY = "empty";

    private TopologyGameTests() {
    }

    // ---- helpers ------------------------------------------------------------------------------

    private static NetworkManager manager(GameTestHelper h) {
        return NetworkManager.get(h.getLevel());
    }

    private static NetworkIndex.Network<BlockPos> network(GameTestHelper h, int x, int y, int z) {
        return manager(h).networkAt(h.absolutePos(new BlockPos(x, y, z)))
                .orElseThrow(() -> new net.minecraft.gametest.framework.GameTestAssertException(
                        "no network at " + x + "," + y + "," + z));
    }

    private static void cablesX(GameTestHelper h, int fromX, int toX, int y, int z, NodeColor color) {
        for (int x = fromX; x <= toX; x++) {
            h.setBlock(x, y, z, RackmountBlocks.cable(color));
        }
    }

    /**
     * A formed network with one Controller and no energy: its topology is online, but it shows
     * {@link ControllerStatus#NO_POWER} because nothing pays the Controller's draw (DESIGN.md §6.4).
     */
    private static final ControllerStatus FORMED = ControllerStatus.NO_POWER;

    private static void assertController(GameTestHelper h, int x, int y, int z, ControllerStatus expected) {
        h.assertBlockProperty(new BlockPos(x, y, z), ControllerBlock.STATUS, expected);
    }

    private static void assertStatus(GameTestHelper h, int x, int y, int z, Topology.Status expected) {
        Topology.Status actual = network(h, x, y, z).topology().status();
        h.assertTrue(actual == expected, "expected " + expected + " at " + x + "," + y + "," + z + " but was " + actual);
    }

    // ---- acceptance: network forms -----------------------------------------------------------------

    @GameTest(template = EMPTY)
    public static void networkForms(GameTestHelper h) {
        Block controller = RackmountBlocks.CONTROLLER.get();
        h.setBlock(1, 1, 1, controller);
        cablesX(h, 2, 6, 1, 1, NodeColor.NONE);
        h.succeedWhen(() -> {
            NetworkIndex.Network<BlockPos> n = network(h, 1, 1, 1);
            h.assertTrue(n.topology().size() == 6, "expected 6 blocks, got " + n.topology().size());
            h.assertTrue(n == network(h, 6, 1, 1), "far end is in a different network");
            assertStatus(h, 1, 1, 1, Topology.Status.ONLINE);
            assertController(h, 1, 1, 1, FORMED);
        });
    }

    @GameTest(template = EMPTY)
    public static void cablesWithoutAControllerAreInert(GameTestHelper h) {
        cablesX(h, 1, 5, 1, 1, NodeColor.NONE);
        h.succeedWhen(() -> assertStatus(h, 3, 1, 1, Topology.Status.NO_CONTROLLER));
    }

    @GameTest(template = EMPTY)
    public static void breakingACableSplitsTheNetwork(GameTestHelper h) {
        h.setBlock(1, 1, 1, RackmountBlocks.CONTROLLER.get());
        cablesX(h, 2, 6, 1, 1, NodeColor.NONE);
        h.startSequence()
                .thenWaitUntil(() -> assertStatus(h, 6, 1, 1, Topology.Status.ONLINE))
                .thenExecute(() -> h.destroyBlock(new BlockPos(4, 1, 1)))
                .thenWaitUntil(() -> {
                    assertStatus(h, 6, 1, 1, Topology.Status.NO_CONTROLLER);
                    assertStatus(h, 2, 1, 1, Topology.Status.ONLINE);
                    h.assertTrue(manager(h).networkAt(h.absolutePos(new BlockPos(4, 1, 1))).isEmpty(),
                            "broken cable still in a network");
                })
                .thenSucceed();
    }

    // ---- acceptance: conflict on two controllers -----------------------------------------------------

    @GameTest(template = EMPTY)
    public static void twoControllersConflict(GameTestHelper h) {
        Block controller = RackmountBlocks.CONTROLLER.get();
        h.setBlock(1, 1, 1, controller);
        cablesX(h, 2, 4, 1, 1, NodeColor.NONE);
        h.setBlock(5, 1, 1, controller);
        h.startSequence()
                .thenWaitUntil(() -> {
                    assertStatus(h, 3, 1, 1, Topology.Status.CONFLICT);
                    assertController(h, 1, 1, 1, ControllerStatus.CONFLICT);
                    assertController(h, 5, 1, 1, ControllerStatus.CONFLICT);
                })
                .thenExecute(() -> h.destroyBlock(new BlockPos(5, 1, 1)))
                .thenWaitUntil(() -> {
                    assertStatus(h, 3, 1, 1, Topology.Status.ONLINE);
                    assertController(h, 1, 1, 1, FORMED);
                })
                .thenSucceed();
    }

    // ---- acceptance: colored cables isolate ----------------------------------------------------------

    @GameTest(template = EMPTY)
    public static void coloredCablesIsolate(GameTestHelper h) {
        Block controller = RackmountBlocks.CONTROLLER.get();
        // controller - red - red | blue - blue - controller: red and blue never connect.
        h.setBlock(1, 1, 1, controller);
        cablesX(h, 2, 3, 1, 1, NodeColor.RED);
        cablesX(h, 4, 5, 1, 1, NodeColor.BLUE);
        h.setBlock(6, 1, 1, controller);
        h.startSequence()
                .thenWaitUntil(() -> {
                    assertStatus(h, 1, 1, 1, Topology.Status.ONLINE);
                    assertStatus(h, 6, 1, 1, Topology.Status.ONLINE);
                    h.assertTrue(network(h, 3, 1, 1) != network(h, 4, 1, 1), "red and blue joined");
                    assertController(h, 1, 1, 1, FORMED);
                    assertController(h, 6, 1, 1, FORMED);
                })
                // Recolor one blue cable red: now red touches blue on one side only, still isolated.
                .thenExecute(() -> h.setBlock(4, 1, 1, RackmountBlocks.cable(NodeColor.RED)))
                .thenWaitUntil(() -> h.assertTrue(network(h, 4, 1, 1) == network(h, 1, 1, 1), "recolored cable did not join red"))
                // An uncolored cable bridges both colors: the two controllers now conflict.
                .thenExecute(() -> h.setBlock(5, 1, 1, RackmountBlocks.cable(NodeColor.NONE)))
                .thenWaitUntil(() -> {
                    assertStatus(h, 1, 1, 1, Topology.Status.CONFLICT);
                    assertController(h, 6, 1, 1, ControllerStatus.CONFLICT);
                })
                .thenSucceed();
    }

    // ---- acceptance: debounce coalesces rebuilds -----------------------------------------------------

    /**
     * Counts flood fills with the manager's global counter, so this test runs alone in its own
     * batch: nothing else in the level may rebuild while it runs.
     */
    @GameTest(template = EMPTY, batch = "rebuild_count")
    public static void debounceCoalescesRebuilds(GameTestHelper h) {
        AABB area = h.getBounds();
        long fillsBefore = manager(h).floodFills();
        long placedAt = h.getLevel().getGameTime();
        // 20 cables and a controller in one tick: one flood fill, not 21.
        h.setBlock(1, 1, 1, RackmountBlocks.CONTROLLER.get());
        for (int i = 0; i < 20; i++) {
            h.setBlock(2 + (i % 5), 1, 1 + (i / 5), RackmountBlocks.cable(NodeColor.NONE));
        }
        int debounce = RackmountConfig.debounceTicks();
        h.startSequence()
                .thenIdle(debounce + 3)
                .thenExecute(() -> {
                    long fills = manager(h).floodFills() - fillsBefore;
                    h.assertTrue(fills == 1, "expected 1 flood fill, got " + fills);
                    long networks = manager(h).recentRebuilds().stream()
                            .filter(r -> r.gameTime() >= placedAt)
                            .filter(r -> area.contains(r.origin().getX() + 0.5, r.origin().getY() + 0.5,
                                    r.origin().getZ() + 0.5))
                            .count();
                    h.assertTrue(networks == 1, "expected 1 network built, got " + networks);
                    h.assertTrue(network(h, 1, 1, 1).topology().size() == 21, "network incomplete");
                })
                .thenSucceed();
    }

    // ---- ports ---------------------------------------------------------------------------------------

    @GameTest(template = EMPTY)
    public static void switchRacksAddPorts(GameTestHelper h) {
        h.setBlock(1, 1, 1, RackmountBlocks.CONTROLLER.get());
        h.setBlock(2, 1, 1, RackmountBlocks.cable(NodeColor.NONE));
        h.setBlock(3, 1, 1, RackmountBlocks.SWITCH_RACK.get());
        h.setBlock(2, 1, 2, RackmountBlocks.SWITCH_RACK.get());
        h.succeedWhen(() -> {
            NetworkIndex.Network<BlockPos> n = network(h, 1, 1, 1);
            long expected = RackmountConfig.CONTROLLER_BASE_PORTS.get()
                    + 2L * RackmountConfig.PORTS_PER_SWITCH.get();
            long capacity = manager(h).ports(n).capacity();
            h.assertTrue(capacity == expected, "expected " + expected + " ports, got " + capacity);
        });
    }
}
