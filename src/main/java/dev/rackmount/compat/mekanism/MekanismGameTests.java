package dev.rackmount.compat.mekanism;

import dev.rackmount.Rackmount;
import dev.rackmount.content.RackmountBlocks;
import dev.rackmount.content.RackmountItems;
import dev.rackmount.content.block.RackStatus;
import dev.rackmount.content.block.TerminalBlock;
import dev.rackmount.content.blockentity.InterfaceAdapter;
import dev.rackmount.content.blockentity.InterfaceAdapter.Stock;
import dev.rackmount.gametest.Adapters;
import dev.rackmount.content.blockentity.MachineRackBlockEntity;
import dev.rackmount.content.blockentity.ServerSlotState;
import dev.rackmount.content.blockentity.StorageRackBlockEntity;
import dev.rackmount.content.item.MachineServerItem;
import dev.rackmount.content.menu.TerminalMenu;
import dev.rackmount.core.processing.MachineGroup;
import dev.rackmount.core.storage.NetworkStorage;
import dev.rackmount.core.storage.StorageTransaction;
import dev.rackmount.gametest.RuntimeGameTests;
import dev.rackmount.packet.TerminalContentsPayload;
import dev.rackmount.storage.ChemicalBridge;
import dev.rackmount.storage.ChemicalKey;
import dev.rackmount.storage.ItemKey;
import dev.rackmount.world.GroupEditor;
import dev.rackmount.world.MachineGroups;
import dev.rackmount.world.NetworkKey;
import dev.rackmount.world.NetworkManager;
import dev.rackmount.world.RackNetwork;
import dev.rackmount.world.RuntimeService;
import dev.rackmount.world.TerminalSession;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import mekanism.api.Action;
import mekanism.api.chemical.ChemicalStack;
import mekanism.api.chemical.IChemicalHandler;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.network.payload.AdvancedOpenScreenPayload;

/**
 * Phase 10 acceptance tests (DESIGN.md §15): the Mekanism ore chain through a Chain group, chemical
 * storage, Interface Adapter and Terminal chemical paths, machine tanks, the Sawmill byproduct and a
 * dupe test of the chemical paths (CLAUDE.md rule 5).
 *
 * <p>Registered through {@code RegisterGameTestsEvent} only when Mekanism is loaded: this class
 * names Mekanism classes, so it carries no {@code @GameTestHolder} (NeoForge loads every class
 * with that annotation). Each test names the {@code rackmount} template namespace itself.
 */
@PrefixGameTestTemplate(false)
public final class MekanismGameTests {

    private static final String NS = Rackmount.MOD_ID;
    private static final BlockPos CONTROLLER = new BlockPos(1, 1, 1);
    /** Storage Rack south of the Controller, out of the way of the rows going east. */
    private static final BlockPos STORAGE = new BlockPos(1, 1, 2);
    private static final ChemicalKey OXYGEN = ChemicalKey.of("mekanism:oxygen");
    private static final ChemicalKey HYDROGEN_CHLORIDE = ChemicalKey.of("mekanism:hydrogen_chloride");
    private static final ChemicalKey REDSTONE = ChemicalKey.of("mekanism:redstone");

    private MekanismGameTests() {
    }

    // ---- helpers ---------------------------------------------------------------------------------

    private static Item mek(String path) {
        Item item = BuiltInRegistries.ITEM.get(ResourceLocation.fromNamespaceAndPath("mekanism", path));
        if (item == Items.AIR) {
            throw new GameTestAssertException("no item mekanism:" + path);
        }
        return item;
    }

    private static ItemStack server(String type) {
        return MachineServerItem.of(RackmountItems.MACHINE_SERVER.get(), ResourceLocation.fromNamespaceAndPath(NS, "mekanism_" + type));
    }

    /** Controller, a Storage Rack with a Chemical Storage Server T1 (and an Item one), powered every tick. */
    private static void buildCore(GameTestHelper h) {
        h.setBlock(CONTROLLER, RackmountBlocks.CONTROLLER.get());
        h.setBlock(STORAGE, RackmountBlocks.STORAGE_RACK.get());
        RuntimeGameTests.powerEachTick(h, CONTROLLER);
        StorageRackBlockEntity storage = h.getBlockEntity(STORAGE);
        storage.slots().setItem(0, new ItemStack(RackmountItems.STORAGE_SERVERS.get(8).get()));
        storage.slots().setItem(1, new ItemStack(RackmountItems.STORAGE_SERVERS.get(0).get()));
    }

    private static void ready(GameTestHelper h) {
        h.assertTrue(NetworkManager.get(h.getLevel()).power(h.absolutePos(CONTROLLER)).map(p -> p.online()).orElse(false),
                "network not online yet");
        StorageRackBlockEntity storage = h.getBlockEntity(STORAGE);
        h.assertTrue(storage.slotState(0) == ServerSlotState.MOUNTED, "chemical server not mounted");
    }

    private static RuntimeService service(GameTestHelper h) {
        return RuntimeService.get(h.getLevel().getServer());
    }

    private static <T> CompletableFuture<T> query(GameTestHelper h, Function<RackNetwork, T> q) {
        var host = NetworkManager.get(h.getLevel()).host(h.absolutePos(CONTROLLER))
                .orElseThrow(() -> new GameTestAssertException("network not running"));
        return service(h).query(host, q);
    }

    private static <K> long insert(NetworkStorage<K> storage, K key, long n) {
        StorageTransaction<K> tx = storage.begin();
        long moved = tx.reserveInsertUpTo(key, n).commit();
        tx.commit();
        return moved;
    }

    /** Puts chemical into the network's storage (test setup). */
    private static void store(GameTestHelper h, ChemicalKey key, long n) {
        query(h, net -> net.accessibleChemicals().map(s -> insert(s, key, n)).orElse(0L)).thenAccept(stored -> {
            if (stored != n) {
                throw new IllegalStateException("stored " + stored + " of " + n + " " + key);
            }
        });
    }

    private static Function<RackNetwork, Long> stored(ChemicalKey key) {
        return n -> n.accessibleChemicals().map(s -> s.available(key)).orElse(-1L);
    }

    /** Repeats a network query until its answer passes (one query in flight at a time). */
    private static final class Probe {
        private CompletableFuture<Long> pending;
        private Long last;

        void expect(GameTestHelper h, Function<RackNetwork, Long> q, java.util.function.LongPredicate ok, String what) {
            if (pending != null && pending.isDone()) {
                last = pending.join();
                pending = null;
                if (ok.test(last)) {
                    return;
                }
            }
            if (pending == null) {
                pending = query(h, q);
            }
            throw new GameTestAssertException(what + " (last answer: " + last + ")");
        }
    }

    private static MachineRackBlockEntity rack(GameTestHelper h, BlockPos pos) {
        return h.getBlockEntity(pos);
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

    private static IChemicalHandler itemHandler(ItemStack stack) {
        IChemicalHandler handler = stack.getCapability(MekanismCompat.CHEMICAL_ITEM);
        if (handler == null) {
            throw new GameTestAssertException("no chemical handler on " + stack);
        }
        return handler;
    }

    private static ChemicalStack stack(ChemicalKey key, long amount) {
        return new ChemicalStack(MekanismChemicalBridge.holder(key).orElseThrow(), amount);
    }

    // ---- acceptance: the 4x ore chain ---------------------------------------------------------------

    /**
     * Injector → Purifier → Crusher → Enricher as a Chain: 3 raw iron and 200 mB hydrogen chloride
     * make 8 shards; 8 × 200 mB oxygen make 8 clumps, then 8 dirty dusts, then 8 iron dusts (the 4x
     * chain gives 8 dusts per 3 raw ores). The tanks take exactly what the operations need.
     */
    @GameTest(template = "empty", templateNamespace = NS, batch = "mekanism10", timeoutTicks = 4000)
    public static void oreChainQuadruplesIron(GameTestHelper h) {
        buildCore(h);
        BlockPos[] racks = {CONTROLLER.east(1), CONTROLLER.east(2), CONTROLLER.east(3), CONTROLLER.east(4)};
        String[] types = {"chemical_injection_chamber", "purification_chamber", "crusher", "enrichment_chamber"};
        for (BlockPos p : racks) {
            h.setBlock(p, RackmountBlocks.MACHINE_RACK.get());
        }
        Probe probe = new Probe();
        h.startSequence()
                .thenWaitUntil(() -> ready(h))
                .thenWaitUntil(() -> h.assertTrue(NetworkManager.get(h.getLevel()).machineCount(h.absolutePos(CONTROLLER))
                        .orElse(-1) == 4, "machines not known yet"))
                .thenExecute(() -> {
                    store(h, HYDROGEN_CHLORIDE, 200);
                    store(h, OXYGEN, 1_600);
                    for (int i = 0; i < 4; i++) {
                        rack(h, racks[i]).slots().setItem(MachineRackBlockEntity.SERVER, server(types[i]));
                    }
                    NetworkKey key = NetworkManager.get(h.getLevel()).keyAt(h.absolutePos(CONTROLLER)).orElseThrow();
                    GroupEditor e = new GroupEditor(h.getLevel(), key);
                    for (int i = 0; i < 3; i++) {
                        Optional<?> error = e.link(h.absolutePos(racks[i]), h.absolutePos(racks[i + 1]));
                        h.assertTrue(error.isEmpty(), "link " + i + " refused: " + error);
                    }
                    MachineGroup<BlockPos, ItemKey> g = MachineGroups.get(h.getLevel().getServer())
                            .groupOf(key, h.absolutePos(racks[0])).orElseThrow();
                    h.assertTrue(g.mode() == MachineGroup.Mode.CHAIN, "should be a Chain");
                    rack(h, racks[0]).slots().setItem(MachineRackBlockEntity.FIRST_INPUT, new ItemStack(Items.RAW_IRON, 3));
                })
                .thenWaitUntil(() -> h.assertTrue(count(rack(h, racks[3]), mek("dust_iron")) == 8,
                        "iron dust: " + count(rack(h, racks[3]), mek("dust_iron"))))
                .thenExecute(() -> {
                    for (int i = 0; i < 4; i++) {
                        MachineRackBlockEntity r = rack(h, racks[i]);
                        for (String left : List.of("shard_iron", "clump_iron", "dirty_dust_iron")) {
                            h.assertTrue(count(r, mek(left)) == 0, "rack " + i + " still has " + left);
                        }
                        h.assertTrue(count(r, Items.RAW_IRON) == 0, "raw iron left");
                        h.assertTrue(r.tankAmount() == 0, "rack " + i + " tank holds " + r.tankAmount() + " " + r.tankKey());
                    }
                })
                .thenWaitUntil(() -> probe.expect(h, stored(OXYGEN), v -> v == 0, "oxygen left in storage"))
                .thenWaitUntil(() -> probe.expect(h, stored(HYDROGEN_CHLORIDE), v -> v == 0, "HCl left in storage"))
                .thenSucceed();
    }

    // ---- an infuser: chemical by tag, used per operation ---------------------------------------------

    @GameTest(template = "empty", templateNamespace = NS, batch = "mekanism10", timeoutTicks = 1000)
    public static void infuserTakesChemicalPerOperation(GameTestHelper h) {
        buildCore(h);
        BlockPos at = CONTROLLER.east();
        h.setBlock(at, RackmountBlocks.MACHINE_RACK.get());
        Probe probe = new Probe();
        h.startSequence()
                .thenWaitUntil(() -> ready(h))
                .thenExecute(() -> {
                    store(h, REDSTONE, 25);
                    rack(h, at).slots().setItem(MachineRackBlockEntity.SERVER, server("metallurgic_infuser"));
                    rack(h, at).slots().setItem(MachineRackBlockEntity.FIRST_INPUT, new ItemStack(Items.COPPER_INGOT, 3));
                })
                .thenWaitUntil(() -> h.assertTrue(count(rack(h, at), mek("alloy_infused")) == 2,
                        "alloys: " + count(rack(h, at), mek("alloy_infused"))))
                .thenIdle(300)
                .thenExecute(() -> {
                    // 25 mB is two operations of 10: the third copper waits for more redstone.
                    h.assertTrue(count(rack(h, at), mek("alloy_infused")) == 2, "a third alloy without redstone");
                    h.assertTrue(count(rack(h, at), Items.COPPER_INGOT) == 1, "copper left: " + count(rack(h, at), Items.COPPER_INGOT));
                    h.assertTrue(rack(h, at).tankAmount() == 5, "tank holds " + rack(h, at).tankAmount());
                    h.assertTrue(rack(h, at).status() == dev.rackmount.content.blockentity.MachineStatus.NO_CHEMICAL,
                            "status " + rack(h, at).status());
                })
                .thenWaitUntil(() -> probe.expect(h, stored(REDSTONE), v -> v == 0, "redstone left in storage"))
                .thenSucceed();
    }

    // ---- the Sawmill's byproduct ---------------------------------------------------------------------

    @GameTest(template = "empty", templateNamespace = NS, batch = "mekanism10", timeoutTicks = 2000)
    public static void sawmillGivesPlanksAndSometimesSawdust(GameTestHelper h) {
        buildCore(h);
        BlockPos at = CONTROLLER.east();
        h.setBlock(at, RackmountBlocks.MACHINE_RACK.get());
        h.startSequence()
                .thenWaitUntil(() -> ready(h))
                .thenExecute(() -> {
                    var type = dev.rackmount.data.ServerTypes.get(ResourceLocation.fromNamespaceAndPath(NS, "mekanism_precision_sawmill"))
                            .orElseThrow(() -> new GameTestAssertException("no sawmill type"));
                    var op = dev.rackmount.processing.MachineHandlers.get(type.handler()).orElseThrow()
                            .resolve(type, List.of(new ItemStack(Items.OAK_LOG)), null, h.getLevel()).orElseThrow();
                    h.assertTrue(op.outputs().size() == 1 && op.outputs().get(0).is(Items.OAK_PLANKS)
                            && op.outputs().get(0).getCount() == 6, "main output " + op.outputs());
                    h.assertTrue(op.chances().size() == 1 && op.chances().get(0).stack().is(mek("sawdust"))
                            && Math.abs(op.chances().get(0).chance() - 0.25) < 1e-9, "byproduct " + op.chances());
                    rack(h, at).slots().setItem(MachineRackBlockEntity.SERVER, server("precision_sawmill"));
                    rack(h, at).slots().setItem(MachineRackBlockEntity.FIRST_INPUT, new ItemStack(Items.OAK_LOG, 6));
                })
                .thenWaitUntil(() -> h.assertTrue(count(rack(h, at), Items.OAK_LOG) == 0 && count(rack(h, at), Items.OAK_PLANKS) == 36,
                        "planks: " + count(rack(h, at), Items.OAK_PLANKS)))
                .thenExecute(() -> h.assertTrue(count(rack(h, at), mek("sawdust")) <= 6,
                        "sawdust: " + count(rack(h, at), mek("sawdust"))))
                .thenSucceed();
    }

    // ---- Interface Adapters ------------------------------------------------------------------------------

    private static final BlockPos INTERFACE = new BlockPos(2, 1, 1);
    private static final BlockPos TARGET = new BlockPos(3, 1, 1);

    private static void placeInterface(GameTestHelper h) {
        // East exports to the tank; up takes imports (an adapter imports only from what it faces).
        Adapters.place(h, INTERFACE, Direction.EAST, Direction.UP);
        h.setBlock(TARGET, BuiltInRegistries.BLOCK.get(ResourceLocation.fromNamespaceAndPath("mekanism", "basic_chemical_tank")));
        // As if a player placed it: Mekanism takes its default side configuration from the item.
        h.getLevel().getBlockEntity(h.absolutePos(TARGET)).applyComponentsFromItemStack(new ItemStack(mek("basic_chemical_tank")));
    }

    private static InterfaceAdapter iface(GameTestHelper h) {
        return Adapters.get(h, INTERFACE, Direction.EAST);
    }

    /** The Mekanism tank's whole handler (no side): the test reads it and drains it back. */
    private static ChemicalBridge.Handler target(GameTestHelper h) {
        return ChemicalBridge.get().block(h.getLevel(), h.absolutePos(TARGET), null)
                .orElseThrow(() -> new GameTestAssertException("the chemical tank has no handler"));
    }

    /** Takes up to {@code n} oxygen out of the Mekanism tank, through whichever side lets it out (its front). */
    private static long drainTarget(GameTestHelper h, long n) {
        for (Direction side : Direction.values()) {
            Optional<ChemicalBridge.Handler> handler = ChemicalBridge.get().block(h.getLevel(), h.absolutePos(TARGET), side);
            long got = handler.map(x -> x.extract(OXYGEN, n, false)).orElse(0L);
            if (got > 0) {
                return got;
            }
        }
        return 0;
    }

    private static ItemStack tankWith(ChemicalKey key, long amount) {
        ItemStack tank = new ItemStack(mek("basic_chemical_tank"));
        if (amount > 0) {
            ChemicalStack left = itemHandler(tank).insertChemical(stack(key, amount), Action.EXECUTE);
            if (!left.isEmpty()) {
                throw new GameTestAssertException("tank item refused " + left.getAmount());
            }
        }
        return tank;
    }

    /** A Mekanism chemical handler puts oxygen in; a stock slot keeps 500 mB in a Mekanism tank. */
    @GameTest(template = "empty", templateNamespace = NS, batch = "mekanism10", timeoutTicks = 600)
    public static void interfaceImportsAndExportsChemicals(GameTestHelper h) {
        buildCore(h);
        placeInterface(h);
        Probe probe = new Probe();
        h.startSequence()
                .thenWaitUntil(() -> ready(h))
                .thenWaitUntil(() -> Adapters.assertOnline(h, INTERFACE))
                .thenExecute(() -> {
                    IChemicalHandler in = h.getLevel().getCapability(MekanismCompat.CHEMICAL_BLOCK, h.absolutePos(INTERFACE), Direction.UP);
                    h.assertTrue(in != null, "no chemical handler on the Interface Adapter");
                    ChemicalStack left = in.insertChemical(stack(OXYGEN, 3_000), Action.EXECUTE);
                    h.assertTrue(left.isEmpty(), "the buffer refused " + left.getAmount());
                    h.assertTrue(in.insertChemical(stack(HYDROGEN_CHLORIDE, 100), Action.SIMULATE).getAmount() == 100,
                            "a second chemical was accepted");
                    h.assertTrue(in.extractChemical(1_000, Action.SIMULATE).isEmpty(), "the buffer can be drained");
                })
                .thenWaitUntil(() -> probe.expect(h, stored(OXYGEN), v -> v == 3_000, "3000 mB stored"))
                .thenExecute(() -> {
                    Stock s = new Stock(tankWith(OXYGEN, 1), 500, false, true);
                    h.assertTrue(s.chemicalKey().equals(Optional.of(OXYGEN)), "stock key " + s.chemicalKey());
                    iface(h).setStock(0, s);
                })
                .thenWaitUntil(() -> h.assertTrue(target(h).amount(OXYGEN) == 500, "target holds " + target(h).amount(OXYGEN)))
                .thenWaitUntil(() -> probe.expect(h, stored(OXYGEN), v -> v == 2_500, "2500 mB left"))
                .thenIdle(40)
                .thenExecute(() -> h.assertTrue(target(h).amount(OXYGEN) == 500, "kept " + target(h).amount(OXYGEN)))
                .thenSucceed();
    }

    /**
     * The target disappears between planning an export and delivering it: the chemical taken out of
     * storage for it goes back (rollback), none is lost.
     */
    @GameTest(template = "empty", templateNamespace = NS, batch = "mekanism10", timeoutTicks = 600)
    public static void refusedChemicalExportGoesBack(GameTestHelper h) {
        buildCore(h);
        placeInterface(h);
        Probe probe = new Probe();
        boolean[] removed = {false};
        h.startSequence()
                .thenWaitUntil(() -> ready(h))
                .thenWaitUntil(() -> Adapters.assertOnline(h, INTERFACE))
                .thenExecute(() -> store(h, OXYGEN, 3_000))
                .thenWaitUntil(() -> probe.expect(h, stored(OXYGEN), v -> v == 3_000, "3000 mB stored"))
                .thenExecute(() -> {
                    BlockPos mine = h.absolutePos(INTERFACE);
                    dev.rackmount.world.InterfaceWork.beforeDeliver = pos -> {
                        if (pos.equals(mine) && !removed[0]) {
                            removed[0] = true;
                            h.setBlock(TARGET, net.minecraft.world.level.block.Blocks.AIR); // it was empty
                        }
                    };
                    iface(h).setStock(0, new Stock(tankWith(OXYGEN, 1), 0, true, true));
                })
                .thenWaitUntil(() -> h.assertTrue(removed[0], "no export was delivered"))
                .thenExecute(() -> dev.rackmount.world.InterfaceWork.beforeDeliver = null)
                .thenWaitUntil(() -> probe.expect(h, stored(OXYGEN), v -> v == 3_000, "the refused export should be back"))
                .thenExecute(() -> h.assertTrue(iface(h).bufferedChemicalAmount() == 0, "chemical left in the buffer"))
                .thenSucceed();
    }

    // ---- Terminal --------------------------------------------------------------------------------------

    @SuppressWarnings("removal")
    @GameTest(template = "empty", templateNamespace = NS, batch = "mekanism10", timeoutTicks = 400)
    public static void terminalPoursAndFillsChemicalTanks(GameTestHelper h) {
        buildCore(h);
        BlockPos terminal = CONTROLLER.east();
        h.setBlock(terminal, RackmountBlocks.TERMINAL.get());
        ServerPlayer[] p = new ServerPlayer[1];
        TerminalSession[] s = new TerminalSession[1];
        Probe probe = new Probe();
        h.startSequence()
                .thenWaitUntil(() -> ready(h))
                .thenExecute(() -> {
                    p[0] = h.makeMockServerPlayerInLevel();
                    BlockPos at = h.absolutePos(terminal);
                    p[0].moveTo(at.getX() + 0.5, at.getY() + 1, at.getZ() + 0.5);
                    p[0].getInventory().clearContent();
                    dev.rackmount.gametest.MockPlayers.allow(p[0], List.of(
                            AdvancedOpenScreenPayload.TYPE.id(), TerminalContentsPayload.TYPE.id()));
                    s[0] = TerminalBlock.open(p[0], h.getLevel(), at).orElseThrow();
                })
                .thenWaitUntil(() -> h.assertTrue(s[0].status() == RackStatus.ONLINE, "terminal " + s[0].status()))
                .thenExecute(() -> {
                    TerminalMenu menu = (TerminalMenu) p[0].containerMenu;
                    menu.setCarried(tankWith(OXYGEN, 800)); // a tank item moves at most 1000 mB at a time
                    menu.clickMenuButton(p[0], TerminalMenu.BUTTON_POUR);
                })
                .thenWaitUntil(() -> probe.expect(h, stored(OXYGEN), v -> v == 800, "800 mB poured in"))
                .thenWaitUntil(() -> h.assertTrue(ChemicalBridge.get().contained(carried(p[0])).isEmpty(),
                        "the tank item still holds " + ChemicalBridge.get().contained(carried(p[0]))))
                .thenExecute(() -> {
                    h.assertTrue(carried(p[0]).is(mek("basic_chemical_tank")), "cursor has " + carried(p[0]));
                    s[0].fillChemical(OXYGEN);
                })
                .thenWaitUntil(() -> h.assertTrue(ChemicalBridge.get().contained(carried(p[0]))
                                .map(a -> a.key().equals(OXYGEN) && a.amount() == 800).orElse(false),
                        "tank item holds " + ChemicalBridge.get().contained(carried(p[0]))))
                .thenWaitUntil(() -> probe.expect(h, stored(OXYGEN), v -> v == 0, "oxygen left in storage"))
                .thenExecute(() -> {
                    p[0].closeContainer();
                    h.getLevel().getServer().getPlayerList().remove(p[0]);
                })
                .thenSucceed();
    }

    private static ItemStack carried(ServerPlayer p) {
        return p.containerMenu.getCarried();
    }

    // ---- machine tanks ---------------------------------------------------------------------------------

    /** Taking the server out sends the tank home; so does breaking the rack. */
    @GameTest(template = "empty", templateNamespace = NS, batch = "mekanism10", timeoutTicks = 1200)
    public static void machineTankGoesBackToStorage(GameTestHelper h) {
        buildCore(h);
        BlockPos at = CONTROLLER.east();
        h.setBlock(at, RackmountBlocks.MACHINE_RACK.get());
        Probe probe = new Probe();
        int[] clumps = new int[1];
        h.startSequence()
                .thenWaitUntil(() -> ready(h))
                .thenExecute(() -> {
                    store(h, OXYGEN, 5_000);
                    rack(h, at).slots().setItem(MachineRackBlockEntity.SERVER, server("purification_chamber"));
                    rack(h, at).slots().setItem(MachineRackBlockEntity.FIRST_INPUT, new ItemStack(mek("shard_iron"), 2));
                })
                .thenWaitUntil(() -> h.assertTrue(rack(h, at).tankAmount() > 0, "tank not filled"))
                .thenWaitUntil(() -> probe.expect(h, stored(OXYGEN), v -> v == 0, "storage should be in the tank"))
                .thenExecute(() -> {
                    clumps[0] = count(rack(h, at), mek("clump_iron"));
                    long expected = 5_000 - 200L * clumps[0];
                    h.assertTrue(rack(h, at).tankAmount() == expected, "tank " + rack(h, at).tankAmount() + ", expected " + expected);
                    rack(h, at).slots().removeItemNoUpdate(MachineRackBlockEntity.SERVER);
                })
                .thenWaitUntil(() -> probe.expect(h, stored(OXYGEN), v -> v == 5_000 - 200L * clumps[0],
                        "tank should be back in storage"))
                .thenExecute(() -> {
                    h.assertTrue(rack(h, at).tankAmount() == 0, "tank still holds " + rack(h, at).tankAmount());
                    rack(h, at).slots().setItem(MachineRackBlockEntity.SERVER, server("purification_chamber"));
                })
                .thenWaitUntil(() -> h.assertTrue(rack(h, at).tankAmount() > 0, "tank not filled again"))
                .thenExecute(() -> {
                    clumps[0] = count(rack(h, at), mek("clump_iron"));
                    h.destroyBlock(at);
                })
                .thenWaitUntil(() -> probe.expect(h, stored(OXYGEN), v -> v == 5_000 - 200L * clumps[0],
                        "a broken rack's tank should be back in storage"))
                .thenSucceed();
    }

    // ---- dupe test of the chemical paths (CLAUDE.md rule 5) --------------------------------------------

    /**
     * Oxygen moves at random between storage, an Interface Adapter's buffer, a Mekanism tank it exports
     * to and a purifier's tank, whose server is taken out and put back. Every tick: what is outside
     * storage (read when the check starts) plus storage (read after) plus what the purifier used must
     * never exceed what there was; once it settles it must equal it exactly.
     */
    @GameTest(template = "empty", templateNamespace = NS, batch = "mekanism10", timeoutTicks = 2400)
    public static void noChemicalDupe(GameTestHelper h) {
        final long total = 20_000;
        buildCore(h);
        placeInterface(h);
        BlockPos machine = CONTROLLER.south().east(); // next to the Storage Rack
        h.setBlock(machine, RackmountBlocks.MACHINE_RACK.get());
        Random random = new Random(10);
        boolean[] running = {false};
        boolean[] checking = {false};
        long[] worst = {0};
        @SuppressWarnings("unchecked")
        CompletableFuture<Long>[] pending = new CompletableFuture[1];
        long[] outsideAtQuery = {0};
        h.onEachTick(() -> {
            if (!running[0]) {
                return;
            }
            // Random moves: the Mekanism tank gives some back to the Interface Adapter; the stock slot changes.
            ChemicalBridge.Handler t = target(h);
            if (random.nextInt(4) == 0) {
                long n = drainTarget(h, 1 + random.nextInt(700));
                long in = iface(h).insertChemical(OXYGEN, n, false);
                if (in < n) {
                    t.insert(OXYGEN, n - in, false);
                }
            }
            if (random.nextInt(20) == 0) {
                iface(h).setStock(0, new Stock(tankWith(OXYGEN, 1), random.nextInt(3_000), random.nextInt(5) == 0, true));
            }
            if (random.nextInt(60) == 0) {
                Container c = rack(h, machine).slots();
                if (c.getItem(MachineRackBlockEntity.SERVER).isEmpty()) {
                    c.setItem(MachineRackBlockEntity.SERVER, server("purification_chamber"));
                } else {
                    c.removeItemNoUpdate(MachineRackBlockEntity.SERVER);
                }
            }
            if (pending[0] != null && pending[0].isDone()) {
                worst[0] = Math.max(worst[0], outsideAtQuery[0] + pending[0].join());
                pending[0] = null;
            }
            if (!checking[0] && pending[0] == null) {
                outsideAtQuery[0] = outside(h, machine); // read before storage is
                pending[0] = query(h, stored(OXYGEN));
            }
        });
        h.startSequence()
                .thenWaitUntil(() -> ready(h))
                .thenWaitUntil(() -> Adapters.assertOnline(h, INTERFACE))
                .thenExecute(() -> {
                    store(h, OXYGEN, total);
                    rack(h, machine).slots().setItem(MachineRackBlockEntity.SERVER, server("purification_chamber"));
                    rack(h, machine).slots().setItem(MachineRackBlockEntity.FIRST_INPUT, new ItemStack(mek("shard_iron"), 64));
                    iface(h).setStock(0, new Stock(tankWith(OXYGEN, 1), 1_000, false, true));
                })
                .thenIdle(5)
                .thenExecute(() -> running[0] = true)
                .thenIdle(1_200)
                .thenExecute(() -> {
                    running[0] = false;
                    h.assertTrue(worst[0] <= total, "oxygen was duplicated: " + worst[0] + " > " + total);
                    // Settle: stop exporting, take the server out (its tank goes home), drain the Mekanism tank in.
                    iface(h).setStock(0, Stock.EMPTY);
                    rack(h, machine).slots().removeItemNoUpdate(MachineRackBlockEntity.SERVER);
                    checking[0] = true;
                })
                .thenWaitUntil(() -> {
                    ChemicalBridge.Handler t = target(h);
                    long n = drainTarget(h, 10_000);
                    long in = iface(h).insertChemical(OXYGEN, n, false);
                    if (in < n) {
                        t.insert(OXYGEN, n - in, false);
                    }
                    h.assertTrue(t.amount(OXYGEN) == 0 && iface(h).bufferedChemicalAmount() == 0
                            && rack(h, machine).tankAmount() == 0, "not settled: target " + t.amount(OXYGEN)
                            + ", buffer " + iface(h).bufferedChemicalAmount() + ", rack tank " + rack(h, machine).tankAmount()
                            + " " + rack(h, machine).status());
                })
                .thenWaitUntil(new Runnable() {
                    private final Probe probe = new Probe();

                    @Override
                    public void run() {
                        long used = 200L * count(rack(h, machine), mek("clump_iron"));
                        probe.expect(h, stored(OXYGEN), v -> v + used == total, "storage + used should be " + total
                                + " (used " + used + ", worst " + worst[0] + ")");
                    }
                })
                .thenSucceed();
    }

    /** Oxygen outside storage, plus what the purifier used (200 mB per clump). */
    private static long outside(GameTestHelper h, BlockPos machine) {
        return target(h).amount(OXYGEN) + iface(h).bufferedChemicalAmount() + rack(h, machine).tankAmount()
                + 200L * count(rack(h, machine), mek("clump_iron"));
    }

    /**
     * Phase 11: a Mekanism recipe from JEI or EMI picks the Mekanism server type, by recipe type
     * (Mekanism's viewer recipes are recipe holders) or else by machine (catalyst / workstation).
     */
    @GameTest(template = "empty", templateNamespace = NS, batch = "mekanism10", timeoutTicks = 100)
    public static void viewerTransferPicksMekanismTypes(GameTestHelper h) {
        var all = dev.rackmount.data.ServerTypes.all();
        ResourceLocation crusher = ResourceLocation.fromNamespaceAndPath(Rackmount.MOD_ID, "mekanism_crusher");
        ResourceLocation enricher = ResourceLocation.fromNamespaceAndPath(Rackmount.MOD_ID, "mekanism_enrichment_chamber");
        List<ResourceLocation> byType = TerminalMenu.typesFor(all, Optional.of(ResourceLocation.fromNamespaceAndPath("mekanism", "crushing")),
                List.of());
        // The plain Crusher first; the crushing factories run its patterns too (DESIGN.md §7.8).
        h.assertTrue(byType.size() == 5 && byType.get(0).equals(crusher)
                && byType.contains(ResourceLocation.fromNamespaceAndPath(Rackmount.MOD_ID, "mekanism_ultimate_crushing_factory")),
                "crushing picks " + byType);
        List<ResourceLocation> byMachine = TerminalMenu.typesFor(all, Optional.empty(),
                List.of(ResourceLocation.fromNamespaceAndPath("mekanism", "enrichment_chamber")));
        h.assertTrue(byMachine.equals(List.of(enricher)), "the enrichment chamber picks " + byMachine);
        h.succeed();
    }

    // ---- slots and upgrades (DESIGN.md §7.6, §7.7) ------------------------------------------------------

    private static dev.rackmount.data.ServerType type(String name) {
        return dev.rackmount.data.ServerTypes.get(ResourceLocation.fromNamespaceAndPath(NS, "mekanism_" + name))
                .orElseThrow(() -> new GameTestAssertException("no server type mekanism_" + name));
    }

    private static dev.rackmount.processing.MachineHandler handler(dev.rackmount.data.ServerType type) {
        return dev.rackmount.processing.MachineHandlers.get(type.handler()).orElseThrow();
    }

    private static dev.rackmount.processing.MachineHandler.Upgrades upgrades(ItemStack... slots) {
        return new dev.rackmount.processing.MachineHandler.Upgrades(List.of(slots), new net.minecraft.nbt.CompoundTag());
    }

    /**
     * Each machine has its own slots and the upgrade slots Mekanism lets it take; upgrades scale time,
     * energy and per-tick chemical as Mekanism does, and the Energy upgrade only lowers energy use.
     */
    @GameTest(template = "empty", templateNamespace = NS, batch = "slots17", timeoutTicks = 100)
    public static void mekanismLayoutsAndUpgradeMath(GameTestHelper h) {
        var enrich = type("enrichment_chamber");
        var purify = type("purification_chamber");
        var combiner = type("combiner");
        var sawmill = type("precision_sawmill");
        var e = handler(enrich).layout(enrich);
        h.assertTrue(e.inputs() == 1 && e.outputs() == 1, "enrichment chamber slots " + e);
        h.assertTrue(e.upgrades().stream().map(u -> u.kind().getPath()).toList().equals(List.of("speed", "energy")),
                "enrichment chamber upgrades " + e.upgrades());
        var p = handler(purify).layout(purify);
        h.assertTrue(p.upgrades().stream().map(u -> u.kind().getPath()).toList().equals(List.of("speed", "energy", "chemical")),
                "purification chamber upgrades " + p.upgrades());
        h.assertTrue(p.upgrades().get(0).max() == 8, "speed max " + p.upgrades().get(0).max());
        h.assertTrue(handler(combiner).layout(combiner).inputs() == 2, "combiner inputs");
        h.assertTrue(handler(sawmill).layout(sawmill).outputs() == 2, "sawmill outputs");
        ItemStack speed = new ItemStack(mek("upgrade_speed"), 8);
        ItemStack energy = new ItemStack(mek("upgrade_energy"), 8);
        ItemStack chemical = new ItemStack(mek("upgrade_chemical"), 8);
        h.assertTrue(handler(purify).acceptsUpgrade(purify, 0, speed) && !handler(purify).acceptsUpgrade(purify, 1, speed)
                && handler(purify).acceptsUpgrade(purify, 1, energy) && handler(purify).acceptsUpgrade(purify, 2, chemical)
                && !handler(purify).acceptsUpgrade(purify, 0, new ItemStack(Items.COBBLESTONE)), "upgrade slots accept the wrong items");

        double m = mekanism.common.config.MekanismConfig.general.maxUpgradeMultiplier.get();
        var op = handler(purify).resolve(purify, List.of(new ItemStack(Items.IRON_ORE)), null, h.getLevel(),
                new dev.rackmount.processing.MachineHandler.Chemicals(OXYGEN, java.util.Set.of())).orElseThrow();
        h.assertTrue(op.chemical() != null && op.chemical().perTick(), "purifying takes oxygen per tick: " + op.chemical());
        var none = handler(purify).upgrade(purify, op, upgrades(), false);
        h.assertTrue(none.op().duration() == 200 && none.energyFactor() == 1, "no upgrades changed the operation");
        var fast = handler(purify).upgrade(purify, op, upgrades(speed), false);
        h.assertTrue(fast.op().duration() == (int) (200 * Math.pow(m, -1)), "8 speed: " + fast.op().duration() + " ticks");
        h.assertTrue(Math.abs(fast.energyFactor() - m * m) < 1e-9, "8 speed draws x" + fast.energyFactor());
        h.assertTrue(fast.op().chemical().amount() == Math.round(op.chemical().amount() * m),
                "8 speed takes " + fast.op().chemical().amount() + " oxygen of " + op.chemical().amount());
        var thrifty = handler(purify).upgrade(purify, op, upgrades(speed, energy, chemical), false);
        h.assertTrue(Math.abs(thrifty.energyFactor() - m) < 1e-9, "8 speed, 8 energy draws x" + thrifty.energyFactor());
        h.assertTrue(thrifty.op().chemical().amount() == op.chemical().amount(), "8 speed, 8 chemical takes "
                + thrifty.op().chemical().amount());
        var half = handler(purify).upgrade(purify, op, upgrades(ItemStack.EMPTY, new ItemStack(mek("upgrade_energy"), 4)), false);
        h.assertTrue(Math.abs(half.energyFactor() - Math.pow(m, -0.5)) < 1e-9 && half.op().duration() == 200,
                "4 energy: x" + half.energyFactor() + ", " + half.op().duration() + " ticks");
        // An item-per-operation chemical (the infuser's) does not scale.
        var infuser = type("metallurgic_infuser");
        var inf = handler(infuser).resolve(infuser, List.of(new ItemStack(Items.COPPER_INGOT)), null, h.getLevel(),
                new dev.rackmount.processing.MachineHandler.Chemicals(REDSTONE, java.util.Set.of())).orElseThrow();
        long infSpeed = handler(infuser).upgrade(infuser, inf, upgrades(speed), false).op().chemical().amount();
        h.assertTrue(infSpeed == inf.chemical().amount(), "the infuser's redstone scaled: " + infSpeed);
        h.succeed();
    }

    /** Speed and Energy upgrades in a rack: the ore is enriched in a tenth of the time, and the upgrades stay. */
    @GameTest(template = "empty", templateNamespace = NS, batch = "slots17", timeoutTicks = 1200)
    public static void speedUpgradesRunInARack(GameTestHelper h) {
        buildCore(h);
        BlockPos at = CONTROLLER.east();
        h.setBlock(at, RackmountBlocks.MACHINE_RACK.get());
        long[] started = new long[1];
        h.startSequence()
                .thenWaitUntil(() -> ready(h))
                .thenExecute(() -> {
                    MachineRackBlockEntity rack = rack(h, at);
                    rack.slots().setItem(MachineRackBlockEntity.SERVER, server("enrichment_chamber"));
                    h.assertTrue(rack.slots().canPlaceItem(MachineRackBlockEntity.FIRST_UPGRADE, new ItemStack(mek("upgrade_speed")))
                            && !rack.slots().canPlaceItem(MachineRackBlockEntity.FIRST_UPGRADE, new ItemStack(mek("upgrade_energy")))
                            && !rack.slots().canPlaceItem(MachineRackBlockEntity.FIRST_UPGRADE + 2, new ItemStack(mek("upgrade_chemical"))),
                            "the rack's upgrade slots take the wrong items");
                    rack.slots().setItem(MachineRackBlockEntity.FIRST_UPGRADE, new ItemStack(mek("upgrade_speed"), 8));
                    rack.slots().setItem(MachineRackBlockEntity.FIRST_UPGRADE + 1, new ItemStack(mek("upgrade_energy"), 8));
                    rack.slots().setItem(MachineRackBlockEntity.FIRST_INPUT, new ItemStack(Items.IRON_ORE, 4));
                    started[0] = h.getTick();
                })
                .thenWaitUntil(() -> h.assertTrue(count(rack(h, at), mek("dust_iron")) == 8, "dust " + count(rack(h, at), mek("dust_iron"))))
                .thenExecute(() -> {
                    long took = h.getTick() - started[0];
                    h.assertTrue(took < 4 * 200 / 2, "4 operations took " + took + " ticks");
                    h.assertTrue(rack(h, at).slots().getItem(MachineRackBlockEntity.FIRST_UPGRADE).getCount() == 8
                            && rack(h, at).slots().getItem(MachineRackBlockEntity.FIRST_UPGRADE + 1).getCount() == 8,
                            "upgrades were used up");
                })
                .thenSucceed();
    }
}
