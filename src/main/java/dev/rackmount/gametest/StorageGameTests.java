package dev.rackmount.gametest;

import dev.rackmount.Rackmount;
import dev.rackmount.content.RackmountBlocks;
import dev.rackmount.content.RackmountDataComponents;
import dev.rackmount.content.RackmountItems;
import dev.rackmount.content.block.RackStatus;
import dev.rackmount.content.block.TerminalBlock;
import dev.rackmount.content.blockentity.ServerSlotState;
import dev.rackmount.content.blockentity.StorageRackBlockEntity;
import dev.rackmount.content.item.StorageServerItem;
import dev.rackmount.content.menu.TerminalMenu;
import dev.rackmount.core.runtime.NetworkHost;
import dev.rackmount.core.storage.StorageView;
import dev.rackmount.packet.TerminalContentsPayload;
import dev.rackmount.storage.FluidKey;
import dev.rackmount.storage.ItemKey;
import dev.rackmount.storage.StorageKind;
import dev.rackmount.world.NetworkManager;
import dev.rackmount.world.RackNetwork;
import dev.rackmount.world.RuntimeService;
import dev.rackmount.world.StorageRegistry;
import dev.rackmount.world.TerminalSession;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.network.payload.AdvancedOpenScreenPayload;

/**
 * Phase 5 acceptance tests (DESIGN.md §15): insert/extract through a Terminal, contents kept by
 * UUID, ID conflicts, Terminal deltas; plus fluids and a dupe test of every Terminal item path
 * (CLAUDE.md rule 5). A mock player drives the Terminal exactly as its packets would.
 */
@GameTestHolder(Rackmount.MOD_ID)
@PrefixGameTestTemplate(false)
public final class StorageGameTests {

    private static final BlockPos CONTROLLER = new BlockPos(1, 1, 1);
    private static final BlockPos RACK = new BlockPos(2, 1, 1);
    private static final BlockPos TERMINAL = new BlockPos(3, 1, 1);

    private StorageGameTests() {
    }

    // ---- helpers ---------------------------------------------------------------------------------

    private static RuntimeService service(GameTestHelper h) {
        return RuntimeService.get(h.getLevel().getServer());
    }

    private static NetworkHost<RackNetwork> host(GameTestHelper h, BlockPos controller) {
        return NetworkManager.get(h.getLevel()).host(h.absolutePos(controller))
                .orElseThrow(() -> new GameTestAssertException("network not running"));
    }

    private static void online(GameTestHelper h, BlockPos controller) {
        h.assertTrue(NetworkManager.get(h.getLevel()).power(h.absolutePos(controller)).map(p -> p.online()).orElse(false),
                "network not online yet");
    }

    /** Controller, Storage Rack and Terminal in a row from {@code controller}, powered every tick. */
    private static void build(GameTestHelper h, BlockPos controller) {
        h.setBlock(controller, RackmountBlocks.CONTROLLER.get());
        h.setBlock(controller.east(), RackmountBlocks.STORAGE_RACK.get());
        h.setBlock(controller.east(2), RackmountBlocks.TERMINAL.get());
        RuntimeGameTests.powerEachTick(h, controller);
    }

    private static StorageRackBlockEntity rack(GameTestHelper h, BlockPos pos) {
        return h.getBlockEntity(pos);
    }

    private static ItemStack server(StorageKind<?> kind, int tier) {
        int index = (kind == StorageKind.FLUID ? 4 : kind == StorageKind.CHEMICAL ? 8 : 0) + tier - 1;
        return new ItemStack(RackmountItems.STORAGE_SERVERS.get(index).get());
    }

    private static ItemStack serverWithId(StorageKind<?> kind, UUID id) {
        ItemStack stack = server(kind, 1);
        stack.set(RackmountDataComponents.STORAGE_ID.get(), id);
        return stack;
    }

    private static ItemKey key(Item item) {
        return new ItemKey(item, DataComponentPatch.EMPTY);
    }

    @SuppressWarnings("removal")
    private static ServerPlayer player(GameTestHelper h) {
        ServerPlayer p = h.makeMockServerPlayerInLevel();
        BlockPos at = h.absolutePos(TERMINAL);
        p.moveTo(at.getX() + 0.5, at.getY() + 1, at.getZ() + 0.5);
        p.getInventory().clearContent();
        // The mock connection never negotiated mod channels: allow the ones a Terminal sends.
        MockPlayers.allow(p, List.of(
                AdvancedOpenScreenPayload.TYPE.id(), TerminalContentsPayload.TYPE.id()));
        return p;
    }

    private static void remove(GameTestHelper h, ServerPlayer p) {
        p.closeContainer();
        h.getLevel().getServer().getPlayerList().remove(p);
    }

    private static TerminalSession open(GameTestHelper h, ServerPlayer p, BlockPos terminal) {
        return TerminalBlock.open(p, h.getLevel(), h.absolutePos(terminal))
                .orElseThrow(() -> new GameTestAssertException("terminal did not open"));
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
        if (p.containerMenu.getCarried().is(item)) {
            n += p.containerMenu.getCarried().getCount();
        }
        return n;
    }

    /**
     * Repeats a network query until its answer passes: a GameTest step re-runs every tick, so each
     * failed answer starts a new query instead of waiting on a stale one.
     */
    static final class Probe<T> {
        private CompletableFuture<T> pending;
        private T last;

        void expect(GameTestHelper h, BlockPos controller, Function<RackNetwork, T> query, Predicate<T> ok, String what) {
            if (pending != null && pending.isDone()) {
                last = pending.join();
                pending = null;
                if (ok.test(last)) {
                    return;
                }
            }
            if (pending == null) {
                pending = service(h).query(host(h, controller), query);
            }
            throw new GameTestAssertException(what + " (last answer: " + last + ")");
        }
    }

    private static long available(RackNetwork n, ItemKey key) {
        return n.accessibleItems().map(s -> s.available(key)).orElse(-1L);
    }

    // ---- acceptance: insert and extract through the Terminal -------------------------------------

    @GameTest(template = "empty", batch = "storage5", timeoutTicks = 400)
    public static void terminalMovesItemsBothWays(GameTestHelper h) {
        build(h, CONTROLLER);
        ItemKey cobble = key(Items.COBBLESTONE);
        ItemKey iron = key(Items.IRON_INGOT);
        ServerPlayer[] p = new ServerPlayer[1];
        TerminalSession[] s = new TerminalSession[1];
        Probe<Long> probe = new Probe<>();
        h.startSequence()
                .thenWaitUntil(() -> online(h, CONTROLLER))
                .thenExecute(() -> rack(h, RACK).slots().setItem(0, server(StorageKind.ITEM, 1)))
                .thenWaitUntil(() -> h.assertTrue(rack(h, RACK).slotState(0) == ServerSlotState.MOUNTED,
                        "server not mounted: " + rack(h, RACK).slotState(0)))
                .thenExecute(() -> {
                    h.assertTrue(StorageServerItem.id(rack(h, RACK).server(0)).isPresent(), "server got no id");
                    p[0] = player(h);
                    s[0] = open(h, p[0], TERMINAL);
                })
                .thenWaitUntil(() -> h.assertTrue(s[0].status() == RackStatus.ONLINE, "terminal " + s[0].status()))
                // Insert the cursor stack, then one item, then shift-click a stack from the inventory.
                .thenExecute(() -> {
                    TerminalMenu m = menu(p[0]);
                    m.setCarried(new ItemStack(Items.COBBLESTONE, 64));
                    m.clickMenuButton(p[0], TerminalMenu.BUTTON_INSERT_ALL);
                    h.assertTrue(m.getCarried().isEmpty(), "cursor not emptied");
                })
                .thenWaitUntil(() -> probe.expect(h, CONTROLLER, n -> available(n, cobble), v -> v == 64, "64 cobblestone stored"))
                .thenExecute(() -> {
                    TerminalMenu m = menu(p[0]);
                    m.setCarried(new ItemStack(Items.COBBLESTONE, 5));
                    m.clickMenuButton(p[0], TerminalMenu.BUTTON_INSERT_ONE);
                    h.assertTrue(m.getCarried().getCount() == 4, "insert one took " + (5 - m.getCarried().getCount()));
                    m.setCarried(ItemStack.EMPTY);
                    p[0].getInventory().setItem(9, new ItemStack(Items.IRON_INGOT, 20));
                    int slot = m.slots.stream().filter(sl -> sl.container == p[0].getInventory() && sl.getContainerSlot() == 9)
                            .findFirst().orElseThrow().index;
                    m.quickMoveStack(p[0], slot);
                    h.assertTrue(p[0].getInventory().getItem(9).isEmpty(), "shift-click left items in the slot");
                })
                .thenWaitUntil(() -> probe.expect(h, CONTROLLER, n -> available(n, cobble) * 1000 + available(n, iron),
                        v -> v == 65_020, "65 cobblestone and 20 iron stored"))
                // Extract a stack to the cursor, part of a stack into the inventory, then more than is left.
                .thenExecute(() -> s[0].extract(cobble, 64, false))
                .thenWaitUntil(() -> h.assertTrue(menu(p[0]).getCarried().getCount() == 64, "cursor has "
                        + menu(p[0]).getCarried().getCount()))
                .thenExecute(() -> {
                    menu(p[0]).setCarried(ItemStack.EMPTY);
                    s[0].extract(iron, 10, true);
                })
                .thenWaitUntil(() -> h.assertTrue(count(p[0], Items.IRON_INGOT) == 10, "inventory has "
                        + count(p[0], Items.IRON_INGOT) + " iron"))
                .thenExecute(() -> s[0].extract(cobble, 64, true)) // only 1 left: gets 1
                .thenWaitUntil(() -> h.assertTrue(count(p[0], Items.COBBLESTONE) == 1, "inventory has "
                        + count(p[0], Items.COBBLESTONE) + " cobblestone"))
                .thenWaitUntil(() -> probe.expect(h, CONTROLLER, n -> available(n, cobble) * 1000 + available(n, iron),
                        v -> v == 10, "nothing but 10 iron left"))
                .thenExecute(() -> remove(h, p[0]))
                .thenSucceed();
    }

    // ---- acceptance: terminal deltas -------------------------------------------------------------

    @GameTest(template = "empty", batch = "storage5", timeoutTicks = 400)
    public static void terminalGetsTheFullListThenOnlyChanges(GameTestHelper h) {
        build(h, CONTROLLER);
        UUID id = UUID.randomUUID();
        Map<ItemKey, Long> start = new HashMap<>();
        for (Item item : List.of(Items.STONE, Items.DIRT, Items.SAND, Items.OAK_LOG, Items.DIAMOND)) {
            start.put(key(item), 100L);
        }
        service(h).registry().setContents(id, start);
        ServerPlayer[] p = new ServerPlayer[1];
        TerminalSession[] s = new TerminalSession[1];
        List<TerminalContentsPayload> sent = new ArrayList<>();
        StorageView<ItemKey> view = new StorageView<>();
        int[] mark = new int[1];
        h.startSequence()
                .thenWaitUntil(() -> online(h, CONTROLLER))
                .thenExecute(() -> rack(h, RACK).slots().setItem(0, serverWithId(StorageKind.ITEM, id)))
                .thenWaitUntil(() -> h.assertTrue(rack(h, RACK).slotState(0) == ServerSlotState.MOUNTED, "not mounted"))
                .thenExecute(() -> {
                    p[0] = player(h);
                    s[0] = open(h, p[0], TERMINAL);
                    s[0].onSent(payload -> {
                        sent.add(payload);
                        Map<ItemKey, Long> delta = new HashMap<>();
                        payload.items().forEach(e -> delta.put(e.getKey(), e.getValue()));
                        if (payload.reset()) {
                            view.clear();
                        }
                        view.apply(delta);
                    });
                })
                .thenWaitUntil(() -> h.assertTrue(view.asMap().equals(start), "full list not received: " + view.asMap()))
                .thenExecute(() -> {
                    h.assertTrue(sent.get(0).reset(), "first packet is not a full list");
                    h.assertTrue(sent.get(0).items().size() == start.size(), "first packet has " + sent.get(0).items().size());
                    mark[0] = sent.size();
                })
                .thenIdle(30)
                .thenExecute(() -> {
                    h.assertTrue(sent.size() == mark[0], (sent.size() - mark[0]) + " packets sent while nothing changed");
                    menu(p[0]).setCarried(new ItemStack(Items.DIAMOND, 7));
                    menu(p[0]).clickMenuButton(p[0], TerminalMenu.BUTTON_INSERT_ALL);
                })
                .thenWaitUntil(() -> h.assertTrue(view.amount(key(Items.DIAMOND)) == 107, "diamonds shown: " + view.amount(key(Items.DIAMOND))))
                .thenExecute(() -> {
                    for (TerminalContentsPayload d : sent.subList(mark[0], sent.size())) {
                        h.assertFalse(d.reset(), "a change was sent as a full list");
                        for (var e : d.items()) {
                            h.assertTrue(e.getKey().equals(key(Items.DIAMOND)), "unchanged key sent: " + e.getKey());
                        }
                    }
                    mark[0] = sent.size();
                    s[0].extract(key(Items.SAND), 64, true);
                    s[0].extract(key(Items.SAND), 64, true);
                })
                .thenWaitUntil(() -> h.assertTrue(!view.asMap().containsKey(key(Items.SAND)), "emptied key still shown"))
                .thenExecute(() -> {
                    Map<ItemKey, Long> expected = new HashMap<>(start);
                    expected.put(key(Items.DIAMOND), 107L);
                    expected.remove(key(Items.SAND));
                    h.assertTrue(view.asMap().equals(expected), "view " + view.asMap() + " expected " + expected);
                    h.assertTrue(count(p[0], Items.SAND) == 100, "player got " + count(p[0], Items.SAND) + " sand");
                    remove(h, p[0]);
                })
                .thenSucceed();
    }

    // ---- acceptance: UUID persistence --------------------------------------------------------------

    @GameTest(template = "empty", batch = "storage5", timeoutTicks = 400)
    public static void serverContentsFollowItsIdBetweenRacksAndNetworks(GameTestHelper h) {
        BlockPos otherController = new BlockPos(1, 1, 5);
        BlockPos otherRack = otherController.east();
        build(h, CONTROLLER);
        build(h, otherController);
        ItemKey gold = key(Items.GOLD_INGOT);
        ServerPlayer[] p = new ServerPlayer[1];
        TerminalSession[] s = new TerminalSession[1];
        ItemStack[] moving = new ItemStack[1];
        UUID[] id = new UUID[1];
        Probe<Long> probe = new Probe<>();
        h.startSequence()
                .thenWaitUntil(() -> {
                    online(h, CONTROLLER);
                    online(h, otherController);
                })
                .thenExecute(() -> rack(h, RACK).slots().setItem(3, server(StorageKind.ITEM, 2)))
                .thenWaitUntil(() -> h.assertTrue(rack(h, RACK).slotState(3) == ServerSlotState.MOUNTED, "not mounted"))
                .thenExecute(() -> {
                    id[0] = StorageServerItem.id(rack(h, RACK).server(3)).orElseThrow();
                    p[0] = player(h);
                    s[0] = open(h, p[0], TERMINAL);
                })
                .thenWaitUntil(() -> h.assertTrue(s[0].status() == RackStatus.ONLINE, "terminal " + s[0].status()))
                .thenExecute(() -> {
                    menu(p[0]).setCarried(new ItemStack(Items.GOLD_INGOT, 33));
                    menu(p[0]).clickMenuButton(p[0], TerminalMenu.BUTTON_INSERT_ALL);
                })
                .thenWaitUntil(() -> probe.expect(h, CONTROLLER, n -> available(n, gold), v -> v == 33, "gold stored"))
                .thenExecute(() -> {
                    remove(h, p[0]);
                    moving[0] = rack(h, RACK).slots().removeItem(3, 1); // the player takes the server out
                    h.assertTrue(StorageServerItem.id(moving[0]).equals(Optional.of(id[0])), "id changed");
                })
                .thenWaitUntil(() -> {
                    StorageRegistry registry = service(h).registry();
                    h.assertTrue(registry.checkedOutBy(id[0]).isEmpty(), "contents not returned");
                    h.assertTrue(registry.contents(id[0]).equals(Map.of(gold, 33L)), "registry has " + registry.contents(id[0]));
                })
                .thenWaitUntil(() -> probe.expect(h, CONTROLLER, n -> available(n, gold), v -> v == 0, "gold still in the first network"))
                .thenExecute(() -> {
                    // The item itself holds only the id (CLAUDE.md rule 6).
                    CompoundTag saved = (CompoundTag) moving[0].save(h.getLevel().registryAccess());
                    h.assertFalse(saved.toString().contains("gold_ingot"), "contents stored on the item: " + saved);
                    rack(h, otherRack).slots().setItem(0, moving[0]);
                })
                .thenWaitUntil(() -> h.assertTrue(rack(h, otherRack).slotState(0) == ServerSlotState.MOUNTED, "not mounted in the second network"))
                .thenWaitUntil(() -> probe.expect(h, otherController, n -> available(n, gold), v -> v == 33, "gold in the second network"))
                .thenSucceed();
    }

    @GameTest(template = "empty", batch = "storage5")
    public static void fluidStorageSurvivesSaveAndLoad(GameTestHelper h) {
        StorageRegistry registry = service(h).registry();
        UUID fluids = UUID.randomUUID();
        UUID items = UUID.randomUUID();
        Map<FluidKey, Long> fluidContents = Map.of(new FluidKey(Fluids.WATER, DataComponentPatch.EMPTY), 64_000L,
                new FluidKey(Fluids.LAVA, DataComponentPatch.EMPTY), 1L);
        registry.setContents(fluids, StorageKind.FLUID, fluidContents);
        registry.setContents(items, Map.of(key(Items.STONE), 9L));
        StorageRegistry reloaded = StorageRegistry.load(registry.save(new CompoundTag(), h.getLevel().registryAccess()),
                h.getLevel().registryAccess());
        h.assertTrue(reloaded.contents(fluids).equals(fluidContents), "fluids changed: " + reloaded.contents(fluids));
        h.assertTrue(reloaded.kind(fluids).orElseThrow() == StorageKind.FLUID, "kind lost");
        h.assertTrue(reloaded.contents(items).equals(Map.of(key(Items.STONE), 9L)), "items changed");
        h.assertTrue(reloaded.checkOut(fluids, StorageKind.ITEM, 99).status() == StorageRegistry.Status.WRONG_KIND,
                "a fluid id was checked out as items");
        h.succeed();
    }

    /** anyCheckedOut is asked every tick and is a count, not a scan (DESIGN.md §16.6): it must stay exact. */
    @GameTest(template = "empty", batch = "storage5")
    public static void checkedOutCountStaysExact(GameTestHelper h) {
        StorageRegistry r = StorageRegistry.load(new CompoundTag(), h.getLevel().registryAccess());
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        h.assertFalse(r.anyCheckedOut(), "empty registry");
        h.assertTrue(r.checkOut(a, StorageKind.ITEM, 1).status() == StorageRegistry.Status.OK, "check out a");
        h.assertTrue(r.anyCheckedOut(), "a is out");
        h.assertTrue(r.checkOut(a, StorageKind.ITEM, 2).status() == StorageRegistry.Status.IN_USE, "a twice");
        h.assertTrue(r.checkOut(b, StorageKind.FLUID, 1).status() == StorageRegistry.Status.OK, "check out b");
        h.assertTrue(r.checkOut(b, StorageKind.ITEM, 1).status() == StorageRegistry.Status.WRONG_KIND, "b as items");
        r.checkIn(a, 1, Map.of());
        h.assertTrue(r.anyCheckedOut(), "b is still out");
        r.checkIn(b, 7, Map.of()); // returned by another network than it went to: still back
        h.assertFalse(r.anyCheckedOut(), "both back");
        r.checkIn(UUID.randomUUID(), 1, Map.of()); // never checked out
        h.assertFalse(r.anyCheckedOut(), "a unit returned that was never out counts nothing");
        h.assertTrue(r.checkOut(a, StorageKind.ITEM, 3).status() == StorageRegistry.Status.OK, "a again");
        h.assertTrue(r.anyCheckedOut(), "a is out again");
        h.succeed();
    }

    // ---- acceptance: ID conflict -------------------------------------------------------------------

    @GameTest(template = "empty", batch = "storage5", timeoutTicks = 400)
    public static void copiedServerIdIsInertUntilTheOriginalLeaves(GameTestHelper h) {
        BlockPos secondRack = new BlockPos(2, 1, 2); // next to the first rack: same network
        BlockPos otherController = new BlockPos(1, 1, 5);
        BlockPos otherRack = otherController.east();
        build(h, CONTROLLER);
        build(h, otherController);
        h.setBlock(secondRack, RackmountBlocks.STORAGE_RACK.get());
        UUID id = UUID.randomUUID();
        ItemKey emerald = key(Items.EMERALD);
        service(h).registry().setContents(id, Map.of(emerald, 12L));
        Probe<Long> here = new Probe<>();
        Probe<Long> there = new Probe<>();
        h.startSequence()
                .thenWaitUntil(() -> {
                    online(h, CONTROLLER);
                    online(h, otherController);
                })
                .thenExecute(() -> rack(h, RACK).slots().setItem(0, serverWithId(StorageKind.ITEM, id)))
                .thenWaitUntil(() -> h.assertTrue(rack(h, RACK).slotState(0) == ServerSlotState.MOUNTED, "original not mounted"))
                .thenExecute(() -> {
                    rack(h, secondRack).slots().setItem(0, serverWithId(StorageKind.ITEM, id)); // copy, same network
                    rack(h, otherRack).slots().setItem(0, serverWithId(StorageKind.ITEM, id));  // copy, other network
                })
                .thenWaitUntil(() -> {
                    h.assertTrue(rack(h, secondRack).slotState(0) == ServerSlotState.CONFLICT, "same-network copy: " + rack(h, secondRack).slotState(0));
                    h.assertTrue(rack(h, otherRack).slotState(0) == ServerSlotState.CONFLICT, "other-network copy: " + rack(h, otherRack).slotState(0));
                    h.assertTrue(rack(h, RACK).slotState(0) == ServerSlotState.MOUNTED, "original lost its mount");
                })
                .thenWaitUntil(() -> here.expect(h, CONTROLLER, n -> available(n, emerald), v -> v == 12, "12 emeralds, counted once"))
                .thenWaitUntil(() -> there.expect(h, otherController, n -> available(n, emerald), v -> v == 0, "copy shows items"))
                // The original leaves: the copy in the same network takes over without a round trip.
                .thenExecute(() -> rack(h, RACK).slots().removeItem(0, 1))
                .thenWaitUntil(() -> h.assertTrue(rack(h, secondRack).slotState(0) == ServerSlotState.MOUNTED, "same-network copy did not take over"))
                .thenWaitUntil(() -> here.expect(h, CONTROLLER, n -> available(n, emerald), v -> v == 12, "emeralds after take-over"))
                .thenExecute(() -> h.assertTrue(rack(h, otherRack).slotState(0) == ServerSlotState.CONFLICT, "other copy mounted while held"))
                // The last copy in the first network leaves: the other network gets it.
                .thenExecute(() -> rack(h, secondRack).slots().removeItem(0, 1))
                .thenWaitUntil(() -> h.assertTrue(rack(h, otherRack).slotState(0) == ServerSlotState.MOUNTED, "other copy never mounted"))
                .thenWaitUntil(() -> there.expect(h, otherController, n -> available(n, emerald), v -> v == 12, "emeralds in the other network"))
                .thenWaitUntil(() -> here.expect(h, CONTROLLER, n -> available(n, emerald), v -> v == 0, "emeralds left behind"))
                .thenSucceed();
    }

    // ---- chemicals (DESIGN.md §12): storage itself needs no Mekanism ----------------------------------

    /**
     * A Chemical Storage Server mounts, stores chemicals by id and keeps them when it is taken out
     * and put back, with or without Mekanism (this test runs in both CI runs).
     */
    @GameTest(template = "empty", batch = "storage5", timeoutTicks = 400)
    public static void chemicalServerKeepsItsContents(GameTestHelper h) {
        build(h, CONTROLLER);
        dev.rackmount.storage.ChemicalKey gas = dev.rackmount.storage.ChemicalKey.of("rackmount:test_gas");
        Probe<Long> probe = new Probe<>();
        Function<RackNetwork, Long> gasStored = n -> n.accessibleChemicals().map(c -> c.available(gas)).orElse(-1L);
        ItemStack[] server = new ItemStack[1];
        h.startSequence()
                .thenWaitUntil(() -> online(h, CONTROLLER))
                .thenExecute(() -> rack(h, RACK).slots().setItem(0, server(StorageKind.CHEMICAL, 1)))
                .thenWaitUntil(() -> h.assertTrue(rack(h, RACK).slotState(0) == ServerSlotState.MOUNTED, "chemical server not mounted"))
                .thenExecute(() -> service(h).query(host(h, CONTROLLER), n -> n.accessibleChemicals().map(c -> {
                    var tx = c.begin();
                    long moved = tx.reserveInsertUpTo(gas, 700).commit();
                    tx.commit();
                    return moved;
                }).orElse(0L)))
                .thenWaitUntil(() -> probe.expect(h, CONTROLLER, gasStored, v -> v == 700, "700 mB stored"))
                .thenExecute(() -> server[0] = rack(h, RACK).slots().removeItemNoUpdate(0))
                .thenWaitUntil(() -> probe.expect(h, CONTROLLER, gasStored, v -> v == 0, "gas still accessible"))
                .thenExecute(() -> rack(h, RACK).slots().setItem(0, server[0]))
                .thenWaitUntil(() -> probe.expect(h, CONTROLLER, gasStored, v -> v == 700, "gas came back"))
                .thenSucceed();
    }

    // ---- fluids ------------------------------------------------------------------------------------

    @GameTest(template = "empty", batch = "storage5", timeoutTicks = 400)
    public static void terminalPoursAndFillsBuckets(GameTestHelper h) {
        build(h, CONTROLLER);
        FluidKey water = new FluidKey(Fluids.WATER, DataComponentPatch.EMPTY);
        ServerPlayer[] p = new ServerPlayer[1];
        TerminalSession[] s = new TerminalSession[1];
        Probe<Long> probe = new Probe<>();
        Function<RackNetwork, Long> waterStored = n -> n.accessibleFluids().map(f -> f.available(water)).orElse(-1L);
        h.startSequence()
                .thenWaitUntil(() -> online(h, CONTROLLER))
                .thenExecute(() -> rack(h, RACK).slots().setItem(0, server(StorageKind.FLUID, 1)))
                .thenWaitUntil(() -> h.assertTrue(rack(h, RACK).slotState(0) == ServerSlotState.MOUNTED, "fluid server not mounted"))
                .thenExecute(() -> {
                    p[0] = player(h);
                    s[0] = open(h, p[0], TERMINAL);
                })
                .thenWaitUntil(() -> h.assertTrue(s[0].status() == RackStatus.ONLINE, "terminal " + s[0].status()))
                .thenExecute(() -> {
                    menu(p[0]).setCarried(new ItemStack(Items.WATER_BUCKET, 2));
                    menu(p[0]).clickMenuButton(p[0], TerminalMenu.BUTTON_POUR);
                })
                .thenWaitUntil(() -> probe.expect(h, CONTROLLER, waterStored, v -> v == 1_000, "1000 mB stored"))
                .thenWaitUntil(() -> h.assertTrue(count(p[0], Items.BUCKET) == 1 && count(p[0], Items.WATER_BUCKET) == 1,
                        "player has " + count(p[0], Items.BUCKET) + " empty, " + count(p[0], Items.WATER_BUCKET) + " full"))
                .thenExecute(() -> {
                    p[0].getInventory().clearContent();
                    menu(p[0]).setCarried(new ItemStack(Items.BUCKET));
                    s[0].fill(water);
                })
                .thenWaitUntil(() -> h.assertTrue(menu(p[0]).getCarried().is(Items.WATER_BUCKET), "cursor has " + menu(p[0]).getCarried()))
                .thenWaitUntil(() -> probe.expect(h, CONTROLLER, waterStored, v -> v == 0, "water left in storage"))
                .thenExecute(() -> {
                    // Nothing to fill with: the bucket stays empty and nothing is taken.
                    menu(p[0]).setCarried(new ItemStack(Items.BUCKET));
                    s[0].fill(water);
                })
                .thenIdle(5)
                .thenExecute(() -> h.assertTrue(menu(p[0]).getCarried().is(Items.BUCKET), "an empty bucket changed: " + menu(p[0]).getCarried()))
                .thenExecute(() -> remove(h, p[0]))
                .thenSucceed();
    }

    // ---- dupe test of every Terminal item path (CLAUDE.md rule 5) ----------------------------------

    /**
     * Random Terminal operations, several in flight at once, against storage small enough to refuse
     * items; then the network stops with requests queued on both sides of the stop; then its
     * controller is destroyed. Every tick: items with the player (read when the check starts) plus
     * items in storage (read after, but before any transfer started later) must never exceed what
     * existed; once things settle they must equal it exactly.
     */
    @GameTest(template = "empty", batch = "storage5", timeoutTicks = 800)
    public static void terminalTransfersNeverDuplicateOrLoseItems(GameTestHelper h) {
        build(h, CONTROLLER);
        List<Item> items = List.of(Items.COBBLESTONE, Items.IRON_INGOT, Items.REDSTONE);
        Map<Item, Long> total = Map.of(Items.COBBLESTONE, 300L, Items.IRON_INGOT, 150L, Items.REDSTONE, 90L);
        UUID unit = UUID.randomUUID();
        Random rnd = new Random(20261220L);
        ServerPlayer[] p = new ServerPlayer[1];
        TerminalSession[] s = new TerminalSession[1];
        int[] steps = {0};
        String[] dupe = new String[1];
        Probe<Map<Item, Long>> settle = new Probe<>();
        @SuppressWarnings("unchecked")
        CompletableFuture<Map<Item, Long>>[] check = new CompletableFuture[1];
        @SuppressWarnings("unchecked")
        Map<Item, Long>[] playerSide = new Map[1];
        h.startSequence()
                .thenWaitUntil(() -> online(h, CONTROLLER))
                .thenExecute(() -> {
                    // Small on purpose: 200 items, 2 types, so inserts are refused part of the time.
                    h.assertTrue(service(h).mount(host(h, CONTROLLER), unit, 200, 2, 0), "mount refused");
                    p[0] = player(h);
                    for (Item item : items) {
                        p[0].getInventory().add(new ItemStack(item, (int) (long) total.get(item)));
                    }
                    s[0] = open(h, p[0], TERMINAL);
                })
                .thenWaitUntil(() -> h.assertTrue(s[0].status() == RackStatus.ONLINE, "terminal " + s[0].status()))
                .thenWaitUntil(() -> {
                    // The conservation check, then one random operation per tick.
                    if (dupe[0] != null) {
                        throw new GameTestAssertException(dupe[0]); // sticky: the test fails with it
                    }
                    if (check[0] != null && check[0].isDone()) {
                        Map<Item, Long> stored = check[0].join();
                        for (Item item : items) {
                            long sum = playerSide[0].get(item) + stored.get(item);
                            if (sum > total.get(item)) {
                                dupe[0] = "DUPE at step " + steps[0] + ": " + sum + " " + item + " (player "
                                        + playerSide[0].get(item) + ", storage " + stored.get(item) + ")";
                                throw new GameTestAssertException(dupe[0]);
                            }
                        }
                        check[0] = null;
                    }
                    if (check[0] == null) {
                        Map<Item, Long> player = new HashMap<>();
                        items.forEach(item -> player.put(item, count(p[0], item)));
                        playerSide[0] = player;
                        check[0] = service(h).query(host(h, CONTROLLER), n -> {
                            Map<Item, Long> stored = new HashMap<>();
                            items.forEach(item -> stored.put(item, n.items().stored(key(item))));
                            return stored;
                        });
                    }
                    randomOperation(rnd, p[0], s[0], items);
                    if (++steps[0] < 200) {
                        throw new GameTestAssertException("running step " + steps[0]);
                    }
                })
                .thenWaitUntil(() -> settled(h, p[0], items, total, unit, false, settle))
                // The network stops with requests queued on both sides of the stop: those before it
                // run, those after it fail and must give everything back.
                .thenExecute(() -> {
                    for (int i = 0; i < 12; i++) {
                        randomOperation(rnd, p[0], s[0], items);
                    }
                    service(h).stopNetwork(host(h, CONTROLLER));
                    for (int i = 0; i < 24; i++) {
                        randomOperation(rnd, p[0], s[0], items);
                    }
                })
                .thenWaitUntil(() -> settled(h, p[0], items, total, unit, true, settle))
                // And destroying the controller then loses nothing either.
                .thenExecute(() -> h.destroyBlock(CONTROLLER))
                .thenWaitUntil(() -> {
                    h.assertTrue(NetworkManager.get(h.getLevel()).host(h.absolutePos(CONTROLLER)).isEmpty(), "network still known");
                    settled(h, p[0], items, total, unit, true, settle);
                })
                .thenExecute(() -> remove(h, p[0]))
                .thenSucceed();
    }

    private static void randomOperation(Random rnd, ServerPlayer p, TerminalSession s, List<Item> items) {
        if (!(p.containerMenu instanceof TerminalMenu m)) {
            return;
        }
        Item item = items.get(rnd.nextInt(items.size()));
        switch (rnd.nextInt(5)) {
            case 0, 1 -> s.extract(key(item), 1 + rnd.nextInt(64), rnd.nextBoolean());
            case 2 -> {
                // Pick up part of a stack onto the cursor and put it (or one) in.
                if (m.getCarried().isEmpty()) {
                    Inventory inv = p.getInventory();
                    for (int i = 0; i < inv.getContainerSize(); i++) {
                        if (!inv.getItem(i).isEmpty() && rnd.nextBoolean()) {
                            m.setCarried(inv.getItem(i).split(1 + rnd.nextInt(inv.getItem(i).getCount())));
                            break;
                        }
                    }
                }
                m.clickMenuButton(p, rnd.nextBoolean() ? TerminalMenu.BUTTON_INSERT_ALL : TerminalMenu.BUTTON_INSERT_ONE);
            }
            case 3 -> m.quickMoveStack(p, rnd.nextInt(36));
            default -> {
                // Put whatever is on the cursor back into the inventory.
                if (!m.getCarried().isEmpty()) {
                    p.getInventory().placeItemBackInInventory(m.getCarried().copyAndClear());
                }
            }
        }
    }

    /**
     * Everything is back: the player plus storage hold exactly the total. While running, storage is
     * read from the network (the registry copy is stale while checked out); once the network has
     * stopped, from the registry.
     */
    private static void settled(GameTestHelper h, ServerPlayer p, List<Item> items, Map<Item, Long> total, UUID unit,
                                boolean stopped, Probe<Map<Item, Long>> probe) {
        if (!stopped) {
            Map<Item, Long> player = new HashMap<>();
            items.forEach(item -> player.put(item, count(p, item)));
            probe.expect(h, CONTROLLER, n -> {
                Map<Item, Long> sums = new HashMap<>();
                items.forEach(item -> sums.put(item, n.items().stored(key(item))));
                return sums;
            }, stored -> items.stream().allMatch(item -> stored.get(item) + count(p, item) == total.get(item)),
                    "not settled: player " + player + ", total " + total);
            return;
        }
        StorageRegistry registry = service(h).registry();
        h.assertTrue(registry.checkedOutBy(unit).isEmpty(), "unit not returned yet");
        @SuppressWarnings("unchecked")
        Map<ItemKey, Long> stored = (Map<ItemKey, Long>) registry.contents(unit);
        StringBuilder bad = new StringBuilder();
        for (Item item : items) {
            long sum = count(p, item) + stored.getOrDefault(key(item), 0L);
            if (sum != total.get(item)) {
                bad.append(item).append(": ").append(sum).append(" of ").append(total.get(item)).append("; ");
            }
        }
        if (!bad.isEmpty()) {
            throw new GameTestAssertException("not settled: " + bad);
        }
    }
}
