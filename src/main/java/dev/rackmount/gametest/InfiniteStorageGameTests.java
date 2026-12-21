package dev.rackmount.gametest;

import dev.rackmount.Rackmount;
import dev.rackmount.content.RackmountBlocks;
import dev.rackmount.content.RackmountItems;
import dev.rackmount.content.block.RackStatus;
import dev.rackmount.content.block.TerminalBlock;
import dev.rackmount.content.blockentity.InterfaceAdapter.Stock;
import dev.rackmount.content.blockentity.ServerSlotState;
import dev.rackmount.content.blockentity.StorageRackBlockEntity;
import dev.rackmount.content.item.StorageServerItem;
import dev.rackmount.content.menu.TerminalMenu;
import dev.rackmount.core.storage.StorageUnit;
import dev.rackmount.packet.TerminalContentsPayload;
import dev.rackmount.storage.FluidKey;
import dev.rackmount.storage.ItemKey;
import dev.rackmount.storage.StorageKind;
import dev.rackmount.world.NetworkManager;
import dev.rackmount.world.RackNetwork;
import dev.rackmount.world.RuntimeService;
import dev.rackmount.world.StorageRegistry;
import dev.rackmount.world.TerminalSession;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.network.payload.AdvancedOpenScreenPayload;

/**
 * Phase 14 acceptance tests (DESIGN.md §15): Infinite Water and Infinite Cobblestone Storage
 * Servers supply without end through the Terminal and Interface Adapters, take no inserts, show in
 * the Terminal, and never make or lose anything when they come and go (CLAUDE.md rule 5).
 */
@GameTestHolder(Rackmount.MOD_ID)
@PrefixGameTestTemplate(false)
public final class InfiniteStorageGameTests {

    private static final BlockPos CONTROLLER = new BlockPos(1, 1, 1);
    private static final BlockPos RACK = new BlockPos(2, 1, 1);
    private static final BlockPos TERMINAL = new BlockPos(3, 1, 1);
    private static final BlockPos ADAPTER = new BlockPos(2, 1, 2);
    private static final BlockPos CHEST = new BlockPos(2, 1, 3);
    private static final ItemKey COBBLE = new ItemKey(Items.COBBLESTONE, DataComponentPatch.EMPTY);
    private static final FluidKey WATER = new FluidKey(Fluids.WATER, DataComponentPatch.EMPTY);
    private static final long INF = StorageUnit.INFINITE;

    private InfiniteStorageGameTests() {
    }

    // ---- helpers ---------------------------------------------------------------------------------

    /** Controller, Storage Rack and Terminal in a row; slot 0 infinite cobblestone, 1 infinite water. */
    private static void build(GameTestHelper h) {
        h.setBlock(CONTROLLER, RackmountBlocks.CONTROLLER.get());
        h.setBlock(RACK, RackmountBlocks.STORAGE_RACK.get());
        h.setBlock(TERMINAL, RackmountBlocks.TERMINAL.get());
        RuntimeGameTests.powerEachTick(h, CONTROLLER);
        rack(h).slots().setItem(0, new ItemStack(RackmountItems.INFINITE_COBBLESTONE_SERVER.get()));
        rack(h).slots().setItem(1, new ItemStack(RackmountItems.INFINITE_WATER_SERVER.get()));
    }

    private static StorageRackBlockEntity rack(GameTestHelper h) {
        return h.getBlockEntity(RACK);
    }

    private static void mounted(GameTestHelper h, int... slots) {
        h.assertTrue(NetworkManager.get(h.getLevel()).power(h.absolutePos(CONTROLLER)).map(p -> p.online()).orElse(false),
                "network not online yet");
        for (int slot : slots) {
            h.assertTrue(rack(h).slotState(slot) == ServerSlotState.MOUNTED, "slot " + slot + " is " + rack(h).slotState(slot));
        }
    }

    private static StorageRegistry registry(GameTestHelper h) {
        return RuntimeService.get(h.getLevel().getServer()).registry();
    }

    private static Function<RackNetwork, Long> cobble() {
        return n -> n.accessibleItems().map(s -> s.available(COBBLE)).orElse(-1L);
    }

    private static Function<RackNetwork, Long> water() {
        return n -> n.accessibleFluids().map(s -> s.available(WATER)).orElse(-1L);
    }

    private static void expect(GameTestHelper h, StorageGameTests.Probe<Long> probe, Function<RackNetwork, Long> q, long want,
                               String what) {
        probe.expect(h, CONTROLLER, q, v -> v == want, what + " should be " + want);
    }

    @SuppressWarnings("removal")
    private static ServerPlayer player(GameTestHelper h) {
        ServerPlayer p = h.makeMockServerPlayerInLevel();
        BlockPos at = h.absolutePos(TERMINAL);
        p.moveTo(at.getX() + 0.5, at.getY() + 1, at.getZ() + 0.5);
        p.getInventory().clearContent();
        MockPlayers.allow(p, List.of(AdvancedOpenScreenPayload.TYPE.id(), TerminalContentsPayload.TYPE.id()));
        return p;
    }

    private static TerminalMenu menu(ServerPlayer p) {
        if (p.containerMenu instanceof TerminalMenu m) {
            return m;
        }
        throw new GameTestAssertException("terminal screen closed");
    }

    private static long count(ServerPlayer p, Item item) {
        long n = 0;
        Inventory inv = p.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            if (inv.getItem(i).is(item)) {
                n += inv.getItem(i).getCount();
            }
        }
        return n + (p.containerMenu.getCarried().is(item) ? p.containerMenu.getCarried().getCount() : 0);
    }

    private static int count(Container c, Item item) {
        int n = 0;
        for (int i = 0; i < c.getContainerSize(); i++) {
            if (c.getItem(i).is(item)) {
                n += c.getItem(i).getCount();
            }
        }
        return n;
    }

    // ---- acceptance: endless extraction through the Terminal; inserts refused ---------------------

    @GameTest(template = "empty", batch = "infinite14", timeoutTicks = 400)
    public static void terminalTakesWithoutEnd(GameTestHelper h) {
        build(h);
        ServerPlayer[] p = new ServerPlayer[1];
        TerminalSession[] s = new TerminalSession[1];
        StorageGameTests.Probe<Long> probe = new StorageGameTests.Probe<>();
        Map<Object, Long> shown = new java.util.concurrent.ConcurrentHashMap<>();
        h.startSequence()
                .thenWaitUntil(() -> mounted(h, 0, 1))
                .thenWaitUntil(() -> expect(h, probe, cobble(), INF, "cobblestone"))
                .thenWaitUntil(() -> expect(h, probe, water(), INF, "water"))
                .thenExecute(() -> {
                    p[0] = player(h);
                    s[0] = TerminalBlock.open(p[0], h.getLevel(), h.absolutePos(TERMINAL))
                            .orElseThrow(() -> new GameTestAssertException("terminal did not open"));
                    s[0].onSent(payload -> {
                        if (payload.reset()) {
                            shown.clear();
                        }
                        payload.items().forEach(e -> shown.put(e.getKey(), e.getValue()));
                        payload.fluids().forEach(e -> shown.put(e.getKey(), e.getValue()));
                    });
                })
                .thenWaitUntil(() -> h.assertTrue(s[0].status() == RackStatus.ONLINE, "terminal " + s[0].status()))
                // Shows in the Terminal.
                .thenWaitUntil(() -> h.assertTrue(Long.valueOf(INF).equals(shown.get(COBBLE))
                                && Long.valueOf(INF).equals(shown.get(WATER)),
                        "terminal does not list the endless supplies: " + shown))
                .thenExecute(() -> s[0].extract(COBBLE, 64, true))
                .thenWaitUntil(() -> h.assertTrue(count(p[0], Items.COBBLESTONE) == 64, "got " + count(p[0], Items.COBBLESTONE)))
                .thenExecute(() -> s[0].extract(COBBLE, 64, true))
                .thenWaitUntil(() -> h.assertTrue(count(p[0], Items.COBBLESTONE) == 128, "got " + count(p[0], Items.COBBLESTONE)))
                .thenExecute(() -> {
                    menu(p[0]).setCarried(new ItemStack(Items.BUCKET));
                    s[0].fill(WATER);
                })
                .thenWaitUntil(() -> h.assertTrue(menu(p[0]).getCarried().is(Items.WATER_BUCKET), "cursor has " + menu(p[0]).getCarried()))
                .thenWaitUntil(() -> expect(h, probe, cobble(), INF, "cobblestone after taking 128"))
                .thenWaitUntil(() -> expect(h, probe, water(), INF, "water after filling a bucket"))
                // Nothing goes in: no other storage, so the water bucket and the cobblestone stay put.
                .thenExecute(() -> menu(p[0]).clickMenuButton(p[0], TerminalMenu.BUTTON_POUR))
                .thenIdle(10)
                .thenExecute(() -> h.assertTrue(menu(p[0]).getCarried().is(Items.WATER_BUCKET),
                        "infinite water took an insert: cursor has " + menu(p[0]).getCarried()))
                .thenExecute(() -> {
                    menu(p[0]).setCarried(new ItemStack(Items.COBBLESTONE, 10));
                    menu(p[0]).clickMenuButton(p[0], TerminalMenu.BUTTON_INSERT_ALL);
                })
                .thenIdle(10)
                .thenExecute(() -> h.assertTrue(menu(p[0]).getCarried().getCount() == 10,
                        "infinite cobblestone took an insert: cursor has " + menu(p[0]).getCarried()))
                // With a real server, inserts go there and come back out first.
                .thenExecute(() -> {
                    menu(p[0]).setCarried(ItemStack.EMPTY);
                    rack(h).slots().setItem(2, new ItemStack(RackmountItems.STORAGE_SERVERS.get(0).get()));
                })
                .thenWaitUntil(() -> mounted(h, 0, 1, 2))
                .thenExecute(() -> {
                    menu(p[0]).setCarried(new ItemStack(Items.COBBLESTONE, 10));
                    menu(p[0]).clickMenuButton(p[0], TerminalMenu.BUTTON_INSERT_ALL);
                })
                .thenWaitUntil(() -> h.assertTrue(menu(p[0]).getCarried().isEmpty(), "insert refused: " + menu(p[0]).getCarried()))
                .thenWaitUntil(() -> expect(h, probe, cobble(), INF + 10, "cobblestone with 10 real"))
                .thenExecute(() -> {
                    p[0].closeContainer();
                    h.getLevel().getServer().getPlayerList().remove(p[0]);
                })
                .thenSucceed();
    }

    // ---- acceptance: endless export through an Interface Adapter --------------------------------

    @GameTest(template = "empty", batch = "infinite14", timeoutTicks = 600)
    public static void adapterPushesUntilTheChestIsFull(GameTestHelper h) {
        build(h);
        h.setBlock(CHEST, Blocks.CHEST);
        Adapters.place(h, ADAPTER, Direction.SOUTH);
        Container chest = (Container) h.getBlockEntity(CHEST);
        int full = chest.getContainerSize() * 64;
        StorageGameTests.Probe<Long> probe = new StorageGameTests.Probe<>();
        h.startSequence()
                .thenWaitUntil(() -> mounted(h, 0, 1))
                .thenWaitUntil(() -> Adapters.assertOnline(h, ADAPTER))
                .thenExecute(() -> Adapters.get(h, ADAPTER, Direction.SOUTH)
                        .setStock(0, new Stock(new ItemStack(Items.COBBLESTONE), 0, true, false)))
                .thenWaitUntil(() -> h.assertTrue(count(chest, Items.COBBLESTONE) == full,
                        "chest has " + count(chest, Items.COBBLESTONE) + " of " + full))
                .thenWaitUntil(() -> expect(h, probe, cobble(), INF, "cobblestone after filling a chest"))
                .thenSucceed();
    }

    // ---- dupe test: servers come and go (CLAUDE.md rule 5) --------------------------------------

    /**
     * An infinite server next to a real one: taking it out leaves exactly what the real one holds,
     * putting it back adds the endless supply again, its id never gets contents, and the real
     * server's contents survive all of it.
     */
    @GameTest(template = "empty", batch = "infinite14", timeoutTicks = 600)
    public static void noDupeWhenServersComeAndGo(GameTestHelper h) {
        build(h);
        StorageGameTests.Probe<Long> probe = new StorageGameTests.Probe<>();
        ItemStack[] taken = new ItemStack[1];
        UUID[] ids = new UUID[2];
        h.startSequence()
                .thenExecute(() -> rack(h).slots().setItem(2, new ItemStack(RackmountItems.STORAGE_SERVERS.get(0).get())))
                .thenWaitUntil(() -> mounted(h, 0, 1, 2))
                .thenExecute(() -> {
                    var host = NetworkManager.get(h.getLevel()).host(h.absolutePos(CONTROLLER)).orElseThrow();
                    RuntimeService.get(h.getLevel().getServer()).query(host, n -> n.accessibleItems().map(st -> {
                        var tx = st.begin();
                        long moved = tx.reserveInsertUpTo(COBBLE, 50).commit();
                        tx.commit();
                        return moved;
                    }).orElse(0L));
                })
                .thenWaitUntil(() -> expect(h, probe, cobble(), INF + 50, "cobblestone"))
                .thenExecute(() -> {
                    ids[0] = StorageServerItem.id(rack(h).server(0)).orElseThrow();
                    ids[1] = StorageServerItem.id(rack(h).server(2)).orElseThrow();
                    taken[0] = rack(h).slots().removeItem(0, 1);
                })
                .thenWaitUntil(() -> expect(h, probe, cobble(), 50, "cobblestone without the infinite server"))
                .thenWaitUntil(() -> h.assertTrue(registry(h).checkedOutBy(ids[0]).isEmpty(), "infinite server still checked out"))
                .thenExecute(() -> h.assertTrue(registry(h).contents(ids[0]).isEmpty(),
                        "infinite server saved contents: " + registry(h).contents(ids[0])))
                .thenExecute(() -> rack(h).slots().setItem(3, taken[0])) // back, in another slot
                .thenWaitUntil(() -> mounted(h, 1, 2, 3))
                .thenWaitUntil(() -> expect(h, probe, cobble(), INF + 50, "cobblestone with it back"))
                // Take the real server out: its 50 are saved, nothing more.
                .thenExecute(() -> rack(h).slots().removeItem(2, 1))
                .thenWaitUntil(() -> expect(h, probe, cobble(), INF, "cobblestone without the real server"))
                .thenWaitUntil(() -> h.assertTrue(registry(h).checkedOutBy(ids[1]).isEmpty(), "real server still checked out"))
                .thenExecute(() -> h.assertTrue(registry(h).contents(ids[1]).equals(Map.of(COBBLE, 50L)),
                        "real server holds " + registry(h).contents(ids[1])))
                .thenExecute(() -> h.assertTrue(registry(h).contents(ids[0]).isEmpty(),
                        "infinite server saved contents: " + registry(h).contents(ids[0])))
                .thenSucceed();
    }

    // ---- the items themselves ----------------------------------------------------------------------

    @GameTest(template = "empty", batch = "infinite14")
    public static void infiniteServersAreStorageServers(GameTestHelper h) {
        StorageServerItem water = RackmountItems.INFINITE_WATER_SERVER.get();
        StorageServerItem cobble = RackmountItems.INFINITE_COBBLESTONE_SERVER.get();
        h.assertTrue(water.isInfinite() && water.kind() == StorageKind.FLUID && WATER.equals(water.supply()),
                "water server supplies " + water.supply());
        h.assertTrue(cobble.isInfinite() && cobble.kind() == StorageKind.ITEM && COBBLE.equals(cobble.supply()),
                "cobblestone server supplies " + cobble.supply());
        h.assertTrue(water.capacity() == 0 && cobble.capacity() == 0, "infinite servers have capacity");
        h.assertTrue(!RackmountItems.STORAGE_SERVERS.get(0).get().isInfinite(), "a T1 server is infinite");
        h.succeed();
    }
}
