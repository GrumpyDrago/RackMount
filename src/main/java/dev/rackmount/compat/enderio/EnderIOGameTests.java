package dev.rackmount.compat.enderio;

import dev.rackmount.Rackmount;
import dev.rackmount.content.RackmountBlocks;
import dev.rackmount.content.RackmountItems;
import dev.rackmount.content.blockentity.MachineRackBlockEntity;
import dev.rackmount.content.blockentity.ServerSlotState;
import dev.rackmount.content.blockentity.StorageRackBlockEntity;
import dev.rackmount.content.item.MachineServerItem;
import dev.rackmount.core.storage.NetworkStorage;
import dev.rackmount.core.storage.StorageTransaction;
import dev.rackmount.data.ServerType;
import dev.rackmount.data.ServerTypes;
import dev.rackmount.gametest.RuntimeGameTests;
import dev.rackmount.processing.MachineHandler;
import dev.rackmount.processing.MachineHandlers;
import dev.rackmount.storage.FluidKey;
import dev.rackmount.world.NetworkManager;
import dev.rackmount.world.RackNetwork;
import dev.rackmount.world.RuntimeService;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.function.LongPredicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * EnderIO Machine Servers (DESIGN.md §12): the SAG Mill, Alloy Smelter and Vat, each read from
 * EnderIO's own recipes and run on a network.
 *
 * <p>Registered through {@code RegisterGameTestsEvent} only when EnderIO is loaded: this class names
 * EnderIO's compat, so it carries no {@code @GameTestHolder} (NeoForge loads every class with that
 * annotation; CLAUDE.md rule 7). Each test names the {@code rackmount} template namespace itself.
 */
@PrefixGameTestTemplate(false)
public final class EnderIOGameTests {

    private static final String NS = Rackmount.MOD_ID;
    private static final BlockPos CONTROLLER = new BlockPos(1, 1, 1);
    private static final BlockPos STORAGE = new BlockPos(1, 1, 2);
    private static final BlockPos RACK = new BlockPos(2, 1, 1);
    private static final FluidKey WATER = FluidKey.of(new FluidStack(Fluids.WATER, 1));

    private EnderIOGameTests() {
    }

    // ---- helpers ---------------------------------------------------------------------------------

    private static Item eio(String path) {
        Item item = BuiltInRegistries.ITEM.get(ResourceLocation.fromNamespaceAndPath("enderio", path));
        if (item == Items.AIR) {
            throw new GameTestAssertException("no item enderio:" + path);
        }
        return item;
    }

    private static ServerType type(String name) {
        return ServerTypes.get(ResourceLocation.fromNamespaceAndPath(NS, "enderio_" + name))
                .orElseThrow(() -> new GameTestAssertException("no server type enderio_" + name));
    }

    private static MachineHandler.Operation resolve(GameTestHelper h, String name, ItemStack... inputs) {
        ServerType type = type(name);
        return MachineHandlers.get(type.handler()).orElseThrow()
                .resolve(type, List.of(inputs), null, h.getLevel(), MachineHandler.Chemicals.NONE, MachineHandler.Fluids.NONE)
                .orElseThrow(() -> new GameTestAssertException(name + " has no operation for " + List.of(inputs)));
    }

    /** Controller, a Storage Rack (item and fluid servers) and a Machine Rack, powered every tick. */
    private static void build(GameTestHelper h) {
        h.setBlock(CONTROLLER, RackmountBlocks.CONTROLLER.get());
        h.setBlock(STORAGE, RackmountBlocks.STORAGE_RACK.get());
        h.setBlock(RACK, RackmountBlocks.MACHINE_RACK.get());
        RuntimeGameTests.powerEachTick(h, CONTROLLER);
        StorageRackBlockEntity storage = h.getBlockEntity(STORAGE);
        storage.slots().setItem(0, new ItemStack(RackmountItems.STORAGE_SERVERS.get(0).get()));
        storage.slots().setItem(1, new ItemStack(RackmountItems.STORAGE_SERVERS.get(4).get()));
    }

    private static void ready(GameTestHelper h) {
        h.assertTrue(NetworkManager.get(h.getLevel()).power(h.absolutePos(CONTROLLER)).map(p -> p.online()).orElse(false),
                "network not online yet");
        StorageRackBlockEntity storage = h.getBlockEntity(STORAGE);
        h.assertTrue(storage.slotState(0) == ServerSlotState.MOUNTED && storage.slotState(1) == ServerSlotState.MOUNTED,
                "storage not mounted");
    }

    private static void install(GameTestHelper h, String name, ItemStack... inputs) {
        MachineRackBlockEntity rack = rack(h);
        rack.slots().setItem(MachineRackBlockEntity.SERVER,
                MachineServerItem.of(RackmountItems.MACHINE_SERVER.get(), ResourceLocation.fromNamespaceAndPath(NS, "enderio_" + name)));
        for (int i = 0; i < inputs.length; i++) {
            rack.slots().setItem(MachineRackBlockEntity.FIRST_INPUT + i, inputs[i]);
        }
    }

    private static MachineRackBlockEntity rack(GameTestHelper h) {
        return h.getBlockEntity(RACK);
    }

    private static int count(GameTestHelper h, Item item) {
        int n = 0;
        Container c = rack(h).slots();
        for (int i = MachineRackBlockEntity.FIRST_INPUT; i < MachineRackBlockEntity.SLOTS; i++) {
            if (c.getItem(i).is(item)) {
                n += c.getItem(i).getCount();
            }
        }
        return n;
    }

    private static <T> CompletableFuture<T> query(GameTestHelper h, Function<RackNetwork, T> q) {
        var host = NetworkManager.get(h.getLevel()).host(h.absolutePos(CONTROLLER))
                .orElseThrow(() -> new GameTestAssertException("network not running"));
        return RuntimeService.get(h.getLevel().getServer()).query(host, q);
    }

    private static <K> long insert(NetworkStorage<K> storage, K key, long n) {
        StorageTransaction<K> tx = storage.begin();
        long moved = tx.reserveInsertUpTo(key, n).commit();
        tx.commit();
        return moved;
    }

    private static Function<RackNetwork, Long> fluid(FluidKey key) {
        return n -> n.accessibleFluids().map(s -> s.available(key)).orElse(-1L);
    }

    /** Repeats a network query until its answer passes (one query in flight at a time). */
    private static final class Probe {
        private CompletableFuture<Long> pending;
        private Long last;

        void expect(GameTestHelper h, Function<RackNetwork, Long> q, LongPredicate ok, String what) {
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

    // ---- tests -------------------------------------------------------------------------------------

    @GameTest(template = "empty", templateNamespace = NS, batch = "enderio16", timeoutTicks = 2000)
    public static void sagMillGrindsOreWithChanceOutputs(GameTestHelper h) {
        build(h);
        h.startSequence()
                .thenWaitUntil(() -> ready(h))
                .thenExecute(() -> {
                    // iron_ore.json: 1 raw iron, a second at 33%, cobblestone at 15%.
                    MachineHandler.Operation op = resolve(h, "sag_mill", new ItemStack(Items.IRON_ORE));
                    h.assertTrue(op.outputs().size() == 1 && op.outputs().get(0).is(Items.RAW_IRON)
                            && op.outputs().get(0).getCount() == 1, "outputs " + op.outputs());
                    h.assertTrue(op.chances().size() == 2 && op.chances().get(0).stack().is(Items.RAW_IRON)
                            && Math.abs(op.chances().get(0).chance() - 0.33) < 1e-6
                            && op.chances().get(1).stack().is(Items.COBBLESTONE), "chances " + op.chances());
                    h.assertTrue(op.needs().size() == 1 && op.needs().get(0).count() == 1, "needs " + op.needs());
                    install(h, "sag_mill", new ItemStack(Items.IRON_ORE, 4));
                })
                .thenWaitUntil(() -> h.assertTrue(count(h, Items.IRON_ORE) == 0 && count(h, Items.RAW_IRON) >= 4,
                        "ore " + count(h, Items.IRON_ORE) + ", raw iron " + count(h, Items.RAW_IRON)))
                .thenExecute(() -> h.assertTrue(count(h, Items.RAW_IRON) <= 8 && count(h, Items.COBBLESTONE) <= 4,
                        "too much: raw iron " + count(h, Items.RAW_IRON) + ", cobblestone " + count(h, Items.COBBLESTONE)))
                .thenSucceed();
    }

    @GameTest(template = "empty", templateNamespace = NS, batch = "enderio16", timeoutTicks = 2000)
    public static void alloySmelterMakesDarkSteel(GameTestHelper h) {
        build(h);
        Item darkSteel = eio("dark_steel_ingot");
        Item coalDust = eio("powdered_coal");
        h.startSequence()
                .thenWaitUntil(() -> ready(h))
                .thenExecute(() -> {
                    // Inputs in any slot order; the three-input recipe wins over any using fewer.
                    MachineHandler.Operation op = resolve(h, "alloy_smelter",
                            new ItemStack(Items.OBSIDIAN), new ItemStack(coalDust), new ItemStack(Items.IRON_INGOT));
                    h.assertTrue(op.outputs().size() == 1 && op.outputs().get(0).is(darkSteel) && op.outputs().get(0).getCount() == 2,
                            "outputs " + op.outputs());
                    h.assertTrue(op.needs().size() == 3, "needs " + op.needs());
                    // A furnace recipe is not an alloy: a lone raw iron does nothing here.
                    ServerType type = type("alloy_smelter");
                    h.assertTrue(MachineHandlers.get(type.handler()).orElseThrow()
                            .resolve(type, List.of(new ItemStack(Items.RAW_IRON)), null, h.getLevel()).isEmpty(),
                            "the Alloy Smelter smelted raw iron");
                    install(h, "alloy_smelter", new ItemStack(Items.IRON_INGOT, 2), new ItemStack(coalDust, 2),
                            new ItemStack(Items.OBSIDIAN, 2));
                })
                .thenWaitUntil(() -> h.assertTrue(count(h, darkSteel) == 4, "dark steel " + count(h, darkSteel)))
                .thenExecute(() -> h.assertTrue(count(h, Items.IRON_INGOT) + count(h, coalDust) + count(h, Items.OBSIDIAN) == 0,
                        "inputs left"))
                .thenSucceed();
    }

    /**
     * Water from network storage and a seed and a crop per operation make hootch, which goes back
     * to network storage. Exactly what each operation takes and gives moves: no fluid is made or
     * lost (CLAUDE.md rule 5).
     */
    @GameTest(template = "empty", templateNamespace = NS, batch = "enderio16", timeoutTicks = 3000)
    public static void vatFermentsHootchFromNetworkWater(GameTestHelper h) {
        build(h);
        long[] perOp = new long[2]; // water taken, hootch given
        FluidKey[] hootch = new FluidKey[1];
        long water = 5_000;
        Probe probe = new Probe();
        h.startSequence()
                .thenWaitUntil(() -> ready(h))
                .thenExecute(() -> {
                    MachineHandler.Operation op = resolve(h, "vat", new ItemStack(Items.WHEAT_SEEDS), new ItemStack(Items.WHEAT));
                    h.assertTrue(op.fluid() != null && op.fluid().key().equals(WATER), "takes " + op.fluid());
                    h.assertTrue(op.fluidOutput() != null && op.outputs().isEmpty() && op.needs().size() == 2,
                            "gives " + op.fluidOutput() + " and " + op.outputs());
                    perOp[0] = op.fluid().amount();
                    perOp[1] = op.fluidOutput().amount();
                    hootch[0] = op.fluidOutput().key();
                    h.assertTrue(BuiltInRegistries.FLUID.getKey(hootch[0].fluid()).getPath().contains("hootch"),
                            "makes " + BuiltInRegistries.FLUID.getKey(hootch[0].fluid()));
                    query(h, n -> n.accessibleFluids().map(s -> insert(s, WATER, water)).orElse(0L));
                })
                .thenWaitUntil(() -> probe.expect(h, fluid(WATER), v -> v == water, "water stored"))
                .thenExecute(() -> install(h, "vat", new ItemStack(Items.WHEAT_SEEDS, 2), new ItemStack(Items.WHEAT, 2)))
                .thenWaitUntil(() -> h.assertTrue(count(h, Items.WHEAT_SEEDS) + count(h, Items.WHEAT) == 0, "reagents left"))
                .thenWaitUntil(() -> probe.expect(h, fluid(hootch[0]), v -> v == 2 * perOp[1], "hootch in storage"))
                .thenWaitUntil(() -> {
                    long tank = rack(h).fluidAmount();
                    probe.expect(h, fluid(WATER), v -> v + tank == water - 2 * perOp[0], "water used (tank " + tank + ")");
                })
                .thenSucceed();
    }

    // ---- slots and upgrades (DESIGN.md §7.6, §7.7) ------------------------------------------------------

    private static MachineHandler.Upgrades upgrades(ItemStack... slots) {
        return new MachineHandler.Upgrades(List.of(slots), new net.minecraft.nbt.CompoundTag());
    }

    private static int total(List<ItemStack> stacks, Item item) {
        return stacks.stream().filter(st -> st.is(item)).mapToInt(ItemStack::getCount).sum();
    }

    /**
     * The SAG Mill's slots (one input, four outputs, a grinding ball and a capacitor), the Alloy
     * Smelter's and the Vat's; a grinding ball and a capacitor change an operation as in EnderIO.
     */
    @GameTest(template = "empty", templateNamespace = NS, batch = "slots17", timeoutTicks = 100)
    public static void enderIOLayoutsAndUpgradeMath(GameTestHelper h) {
        ServerType sag = type("sag_mill");
        MachineHandler mill = MachineHandlers.get(sag.handler()).orElseThrow();
        MachineHandler.Layout layout = mill.layout(sag);
        h.assertTrue(layout.inputs() == 1 && layout.outputs() == 4 && layout.upgrades().size() == 2
                && layout.upgrades().get(0).kind().equals(EnderIOHandlers.GRINDING_BALL)
                && layout.upgrades().get(1).kind().equals(EnderIOHandlers.CAPACITOR), "SAG Mill slots " + layout);
        ServerType alloy = type("alloy_smelter");
        MachineHandler.Layout alloyLayout = MachineHandlers.get(alloy.handler()).orElseThrow().layout(alloy);
        h.assertTrue(alloyLayout.inputs() == 3 && alloyLayout.outputs() == 1 && alloyLayout.upgrades().size() == 1,
                "Alloy Smelter slots " + alloyLayout);
        ServerType vat = type("vat");
        MachineHandler.Layout vatLayout = MachineHandlers.get(vat.handler()).orElseThrow().layout(vat);
        h.assertTrue(vatLayout.inputs() == 2 && vatLayout.outputs() == 0 && vatLayout.upgrades().isEmpty(), "Vat slots " + vatLayout);

        ItemStack ball = new ItemStack(eio("dark_steel_grinding_ball"));
        ItemStack octadic = new ItemStack(eio("octadic_capacitor"));
        h.assertTrue(mill.acceptsUpgrade(sag, 0, ball) && mill.acceptsUpgrade(sag, 1, octadic)
                && !mill.acceptsUpgrade(sag, 1, ball) && !mill.acceptsUpgrade(sag, 0, octadic)
                && !mill.acceptsUpgrade(sag, 0, new ItemStack(Items.IRON_INGOT)), "SAG Mill upgrade slots accept the wrong items");

        MachineHandler.Operation op = resolve(h, "sag_mill", new ItemStack(Items.IRON_ORE));
        // Dark steel ball: outputs x1.35, chances x2, power x0.7.
        MachineHandler.Upgraded balled = mill.upgrade(sag, op, upgrades(ball), false);
        h.assertTrue(balled.op().duration() == Math.round(120 * 0.7f), "ball time " + balled.op().duration());
        h.assertTrue(total(balled.op().outputs(), Items.RAW_IRON) == 1, "ball outputs " + balled.op().outputs());
        double rawIron = balled.op().chances().stream().filter(c -> c.stack().is(Items.RAW_IRON)).mapToDouble(MachineHandler.Chance::chance).sum();
        double cobble = balled.op().chances().stream().filter(c -> c.stack().is(Items.COBBLESTONE)).mapToDouble(MachineHandler.Chance::chance).sum();
        // Raw iron: the fraction pass (0.35) of the sure one, the bonus one at 0.66 in both passes; cobblestone at 0.30.
        h.assertTrue(Math.abs(rawIron - (0.35 + 0.66 + 0.35 * 0.66)) < 1e-4, "ball raw iron chances " + rawIron);
        h.assertTrue(Math.abs(cobble - (0.30 + 0.35 * 0.30)) < 1e-4, "ball cobblestone chances " + cobble);
        MachineHandler.Operation lent = mill.upgrade(sag, op, upgrades(ball), true).op();
        h.assertTrue(lent.outputs().size() == op.outputs().size()
                && ItemStack.matches(lent.outputs().get(0), op.outputs().get(0))
                && lent.chances().size() == op.chances().size() && lent.duration() == op.duration(),
                "a lent operation changed: " + lent);
        float level = octadic.get(com.enderio.enderio.init.EIODataComponents.CAPACITOR_DATA)
                .getModifier(com.enderio.enderio.api.capacitor.CapacitorModifier.ENERGY_USE);
        h.assertTrue(level > 1, "octadic capacitor level " + level);
        MachineHandler.Upgraded fast = mill.upgrade(sag, op, upgrades(ItemStack.EMPTY, octadic), false);
        h.assertTrue(fast.op().duration() == Math.max(1, Math.round(120 / (level * level)))
                && Math.abs(fast.energyFactor() - level * level) < 1e-4,
                "octadic: " + fast.op().duration() + " ticks at x" + fast.energyFactor());
        h.succeed();
    }

    /**
     * Grinding balls wear by the energy they are used for and are taken from the slot one at a
     * time: two Conductive Iron balls (40,000) on iron ore (2,400 each) last 16 operations and a
     * part, so after 20 the second is in use with 3 operations of wear. No ball is made or lost
     * (CLAUDE.md rule 5).
     */
    @GameTest(template = "empty", templateNamespace = NS, batch = "slots17", timeoutTicks = 4000)
    public static void grindingBallsWearOut(GameTestHelper h) {
        build(h);
        Item ball = eio("conductive_alloy_grinding_ball");
        h.onEachTick(() -> {
            MachineRackBlockEntity rack = rack(h);
            if (rack.layout().upgrades().isEmpty()) {
                return;
            }
            int inSlot = rack.slots().getItem(MachineRackBlockEntity.FIRST_UPGRADE).getCount();
            boolean inUse = rack.upgrades().state().contains("ball");
            int ops = 20 - count(h, Items.IRON_ORE);
            // Balls taken so far: one per 17 operations begun.
            int taken = ops == 0 ? 0 : (ops - 1) / 17 + 1;
            if (inSlot != 2 - taken) {
                throw new GameTestAssertException("after " + ops + " ops " + inSlot + " balls in the slot");
            }
            if (inUse != (ops > 0 && ops % 17 != 0)) {
                throw new GameTestAssertException("after " + ops + " ops a ball in use: " + inUse);
            }
        });
        h.startSequence()
                .thenWaitUntil(() -> ready(h))
                .thenExecute(() -> {
                    install(h, "sag_mill");
                    rack(h).slots().setItem(MachineRackBlockEntity.FIRST_UPGRADE, new ItemStack(ball, 2));
                    rack(h).slots().setItem(MachineRackBlockEntity.FIRST_INPUT, new ItemStack(Items.IRON_ORE, 20));
                })
                .thenWaitUntil(() -> h.assertTrue(count(h, Items.IRON_ORE) == 0, "ore left " + count(h, Items.IRON_ORE)))
                .thenExecute(() -> {
                    var state = rack(h).upgrades().state();
                    h.assertTrue(state.getString("ball").equals("enderio:conductive_alloy_grinding_ball")
                            && state.getInt("damage") == 3 * 2400, "ball state " + state);
                    h.assertTrue(rack(h).slots().getItem(MachineRackBlockEntity.FIRST_UPGRADE).isEmpty(), "balls left in the slot");
                    h.assertTrue(count(h, Items.RAW_IRON) >= 20, "raw iron " + count(h, Items.RAW_IRON));
                })
                .thenSucceed();
    }

    /**
     * A mod's upgrades work only in its own Machine Servers (DESIGN.md §7.7, hard rule 12): a
     * Mekanism upgrade cannot go into a SAG Mill's slots nor an EnderIO capacitor into a Mekanism
     * machine's. One put there anyway (a command, an old save) is ignored by operations, and writing
     * back a worn grinding ball leaves it where it is. The Mekanism half runs only with Mekanism.
     */
    @GameTest(template = "empty", templateNamespace = NS, batch = "slots17", timeoutTicks = 100)
    public static void upgradesOnlyWorkInTheirOwnModsServers(GameTestHelper h) {
        h.setBlock(RACK, RackmountBlocks.MACHINE_RACK.get());
        MachineRackBlockEntity rack = rack(h);
        install(h, "sag_mill");
        rack.settleLayout();
        int ball = MachineRackBlockEntity.FIRST_UPGRADE;
        int cap = MachineRackBlockEntity.FIRST_UPGRADE + 1;
        ItemStack capacitor = new ItemStack(eio("octadic_capacitor"));
        h.assertTrue(rack.slots().canPlaceItem(cap, capacitor), "the SAG Mill refuses its own capacitor");
        Item speed = BuiltInRegistries.ITEM.get(ResourceLocation.fromNamespaceAndPath("mekanism", "upgrade_speed"));
        if (speed != Items.AIR) {
            ItemStack mek = new ItemStack(speed, 8);
            h.assertTrue(!rack.slots().canPlaceItem(ball, mek) && !rack.slots().canPlaceItem(cap, mek),
                    "a Mekanism upgrade fits a SAG Mill");
            // Put there anyway: operations see an empty slot, and a ball write-back keeps it.
            rack.slots().setItem(cap, mek.copy());
            h.assertTrue(rack.upgrades().slot(1).isEmpty(), "the SAG Mill uses a Mekanism upgrade: " + rack.upgrades().slot(1));
            rack.replaceUpgrades(new MachineHandler.UpgradeUse(List.of(ItemStack.EMPTY, ItemStack.EMPTY), new net.minecraft.nbt.CompoundTag()));
            h.assertTrue(ItemStack.matches(rack.slots().getItem(cap), mek), "the write-back removed the Mekanism upgrade: "
                    + rack.slots().getItem(cap));
            rack.slots().setItem(cap, ItemStack.EMPTY);

            // And the other way round: an EnderIO capacitor in a Mekanism machine.
            rack.slots().setItem(MachineRackBlockEntity.SERVER, MachineServerItem.of(RackmountItems.MACHINE_SERVER.get(),
                    ResourceLocation.fromNamespaceAndPath(NS, "mekanism_enrichment_chamber")));
            rack.settleLayout();
            h.assertTrue(rack.layout().upgrades().size() == 2, "enrichment chamber layout " + rack.layout());
            h.assertTrue(rack.slots().canPlaceItem(ball, mek), "the enrichment chamber refuses a speed upgrade");
            h.assertTrue(!rack.slots().canPlaceItem(ball, capacitor) && !rack.slots().canPlaceItem(cap, capacitor),
                    "an EnderIO capacitor fits a Mekanism machine");
            rack.slots().setItem(ball, capacitor.copy());
            h.assertTrue(rack.upgrades().slot(0).isEmpty(), "the enrichment chamber uses a capacitor");
            rack.slots().setItem(ball, mek.copy());
            h.assertTrue(rack.upgrades().slot(0).getCount() == 8, "its own speed upgrades are ignored");
        }
        h.succeed();
    }
}
