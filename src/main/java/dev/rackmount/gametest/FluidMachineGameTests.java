package dev.rackmount.gametest;

import dev.rackmount.Rackmount;
import dev.rackmount.config.RackmountConfig;
import dev.rackmount.content.RackmountBlocks;
import dev.rackmount.content.RackmountItems;
import dev.rackmount.content.blockentity.MachineRackBlockEntity;
import dev.rackmount.content.blockentity.MachineStatus;
import dev.rackmount.content.blockentity.ServerSlotState;
import dev.rackmount.content.blockentity.StorageRackBlockEntity;
import dev.rackmount.content.item.MachineServerItem;
import dev.rackmount.core.storage.NetworkStorage;
import dev.rackmount.core.storage.StorageTransaction;
import dev.rackmount.data.ServerType;
import dev.rackmount.data.ServerTypes;
import dev.rackmount.processing.MachineHandler;
import dev.rackmount.processing.MachineHandlers;
import dev.rackmount.storage.FluidKey;
import dev.rackmount.storage.ItemKey;
import dev.rackmount.world.NetworkManager;
import dev.rackmount.world.RackNetwork;
import dev.rackmount.world.RuntimeService;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.function.LongPredicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * Fluids in Machine Racks (DESIGN.md §7.3): a recipe's fluid comes from the rack's fluid tank, which
 * the network keeps topped up; its fluid output goes through the rack's fluid output tank into the
 * network's fluid storage; both tanks go home when the server is taken out or the rack is broken;
 * plus a dupe test of the fluid paths (CLAUDE.md rule 5).
 *
 * <p>No built-in server type uses fluids, so these tests add one that exists only in GameTest runs:
 * 1 sand and 250 mB water give 1 clay ball and 100 mB lava, in 10 ticks.
 */
@GameTestHolder(Rackmount.MOD_ID)
@PrefixGameTestTemplate(false)
public final class FluidMachineGameTests {

    private static final BlockPos CONTROLLER = new BlockPos(1, 1, 1);
    private static final BlockPos STORAGE = new BlockPos(1, 1, 2);
    private static final BlockPos MACHINE = new BlockPos(2, 1, 1);
    static final ResourceLocation TYPE = ResourceLocation.fromNamespaceAndPath(Rackmount.MOD_ID, "test_fluid");
    private static final ResourceLocation HANDLER = ResourceLocation.fromNamespaceAndPath(Rackmount.MOD_ID, "test_fluid");
    static final FluidKey WATER = new FluidKey(Fluids.WATER, DataComponentPatch.EMPTY);
    static final FluidKey LAVA = new FluidKey(Fluids.LAVA, DataComponentPatch.EMPTY);
    private static final long WATER_PER_OP = 250;
    private static final long LAVA_PER_OP = 100;

    private FluidMachineGameTests() {
    }

    // ---- the test machine --------------------------------------------------------------------------

    /** Sand + water → clay ball + lava. Recipes whose water the network lacks come last, like chemicals. */
    private static final class TestFluidHandler implements MachineHandler {
        @Override
        public Optional<Operation> resolve(ServerType type, List<ItemStack> inputs, Item selected, ServerLevel level) {
            return resolve(type, inputs, selected, level, Chemicals.NONE, MachineHandler.Fluids.NONE);
        }

        @Override
        public Optional<Operation> resolve(ServerType type, List<ItemStack> inputs, Item selected, ServerLevel level,
                                           Chemicals chemicals, MachineHandler.Fluids fluids) {
            if (inputs.stream().noneMatch(s -> s.is(Items.SAND)) || fluids.missing().contains(WATER)) {
                return Optional.empty();
            }
            return Optional.of(new Operation(7, List.of(new Need(new ItemKey(Items.SAND, DataComponentPatch.EMPTY), 1)),
                    List.of(new ItemStack(Items.CLAY_BALL)), type.ticksPerOperation(), null, List.of(),
                    new FluidAmount(WATER, WATER_PER_OP), List.of(new FluidAmount(LAVA, LAVA_PER_OP))));
        }

        @Override
        public boolean usesFluids() {
            return true;
        }

        @Override
        public Optional<Integer> slotFor(ServerType type, ItemStack stack, Item selected, ServerLevel level) {
            return stack.is(Items.SAND) ? Optional.of(0) : Optional.empty();
        }

        @Override
        public boolean hasRecipeTime() {
            return false;
        }
    }

    static synchronized void install() {
        if (MachineHandlers.get(HANDLER).isEmpty()) {
            MachineHandlers.register(HANDLER, new TestFluidHandler());
        }
        ServerTypes.addForTests(TYPE, new ServerType(List.of(), ResourceLocation.withDefaultNamespace("cauldron"), List.of(),
                HANDLER, 10, 10, 1, 1));
    }

    // ---- helpers ---------------------------------------------------------------------------------

    /** Controller, a Storage Rack (Item Storage Server T1, plus a Fluid one if asked) and a Machine Rack. */
    private static void build(GameTestHelper h, boolean fluidStorage) {
        install();
        h.setBlock(CONTROLLER, RackmountBlocks.CONTROLLER.get());
        h.setBlock(STORAGE, RackmountBlocks.STORAGE_RACK.get());
        h.setBlock(MACHINE, RackmountBlocks.MACHINE_RACK.get());
        RuntimeGameTests.powerEachTick(h, CONTROLLER);
        StorageRackBlockEntity storage = h.getBlockEntity(STORAGE);
        storage.slots().setItem(0, new ItemStack(RackmountItems.STORAGE_SERVERS.get(0).get()));
        if (fluidStorage) {
            storage.slots().setItem(1, fluidServer());
        }
    }

    static ItemStack fluidServer() {
        return new ItemStack(RackmountItems.STORAGE_SERVERS.get(4).get());
    }

    private static void ready(GameTestHelper h) {
        h.assertTrue(NetworkManager.get(h.getLevel()).power(h.absolutePos(CONTROLLER)).map(p -> p.online()).orElse(false),
                "network not online yet");
        h.assertTrue(NetworkManager.get(h.getLevel()).machineCount(h.absolutePos(CONTROLLER)).orElse(0) == 1,
                "network does not know the Machine Rack yet");
        StorageRackBlockEntity storage = h.getBlockEntity(STORAGE);
        h.assertTrue(storage.slots().getItem(1).isEmpty() || storage.slotState(1) == ServerSlotState.MOUNTED,
                "fluid server not mounted");
    }

    private static ItemStack server() {
        return MachineServerItem.of(RackmountItems.MACHINE_SERVER.get(), TYPE);
    }

    private static MachineRackBlockEntity rack(GameTestHelper h) {
        return h.getBlockEntity(MACHINE);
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

    /** Puts fluid into the network's storage (test setup). */
    static void store(GameTestHelper h, FluidKey key, long n) {
        query(h, net -> net.accessibleFluids().map(s -> insert(s, key, n)).orElse(0L)).thenAccept(stored -> {
            if (stored != n) {
                throw new IllegalStateException("stored " + stored + " of " + n + " " + key);
            }
        });
    }

    static Function<RackNetwork, Long> stored(FluidKey key) {
        return n -> n.accessibleFluids().map(s -> s.available(key)).orElse(-1L);
    }

    /** Repeats a network query until its answer passes (one query in flight at a time). */
    static final class Probe {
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

    // ---- fluid in, fluid out, back home --------------------------------------------------------------

    /**
     * 600 mB water is two operations: the third sand waits (Needs fluid) with 100 mB in the tank, the
     * lava goes to storage. Taking the server out sends the water home; breaking the rack sends home
     * what its tanks hold.
     */
    @GameTest(template = "empty", batch = "fluid_machines", timeoutTicks = 1200)
    public static void fluidRecipeTakesAndGivesFluid(GameTestHelper h) {
        build(h, true);
        Probe probe = new Probe();
        h.startSequence()
                .thenWaitUntil(() -> ready(h))
                .thenExecute(() -> {
                    store(h, WATER, 600);
                    rack(h).slots().setItem(MachineRackBlockEntity.SERVER, server());
                    rack(h).slots().setItem(MachineRackBlockEntity.FIRST_INPUT, new ItemStack(Items.SAND, 3));
                })
                .thenWaitUntil(() -> h.assertTrue(count(h, Items.CLAY_BALL) == 2, "clay: " + count(h, Items.CLAY_BALL)))
                .thenWaitUntil(() -> probe.expect(h, stored(LAVA), v -> v == 2 * LAVA_PER_OP, "lava should be in storage"))
                .thenIdle(60)
                .thenExecute(() -> {
                    h.assertTrue(count(h, Items.CLAY_BALL) == 2, "a third clay ball without water");
                    h.assertTrue(count(h, Items.SAND) == 1, "sand left: " + count(h, Items.SAND));
                    h.assertTrue(rack(h).fluidAmount() == 100, "fluid tank holds " + rack(h).fluidAmount());
                    h.assertTrue(rack(h).fluidOutAmount() == 0, "output tank holds " + rack(h).fluidOutAmount());
                    h.assertTrue(rack(h).status() == MachineStatus.NO_FLUID, "status " + rack(h).status());
                })
                .thenWaitUntil(() -> probe.expect(h, stored(WATER), v -> v == 0, "water left in storage"))
                .thenExecute(() -> rack(h).slots().removeItemNoUpdate(MachineRackBlockEntity.SERVER))
                .thenWaitUntil(() -> probe.expect(h, stored(WATER), v -> v == 100, "the tank's water should be back"))
                .thenExecute(() -> {
                    h.assertTrue(rack(h).fluidAmount() == 0, "tank still holds " + rack(h).fluidAmount());
                    store(h, WATER, 400);
                    rack(h).slots().setItem(MachineRackBlockEntity.SERVER, server());
                })
                // 500 mB: the last sand runs, 250 mB stays in the tank.
                .thenWaitUntil(() -> h.assertTrue(count(h, Items.CLAY_BALL) == 3, "clay: " + count(h, Items.CLAY_BALL)))
                .thenWaitUntil(() -> h.assertTrue(rack(h).fluidAmount() == 250 && rack(h).fluidOutAmount() == 0,
                        "tanks " + rack(h).fluidAmount() + " / " + rack(h).fluidOutAmount()))
                .thenExecute(() -> {
                    rack(h).setFluidOut(LAVA, 30); // as if storage had refused some
                    h.destroyBlock(MACHINE);
                })
                .thenWaitUntil(() -> probe.expect(h, stored(WATER), v -> v == 250, "a broken rack's water should be back"))
                .thenWaitUntil(() -> probe.expect(h, stored(LAVA), v -> v == 3 * LAVA_PER_OP + 30,
                        "a broken rack's lava should be back"))
                .thenSucceed();
    }

    /**
     * No fluid storage: the output tank fills and the rack stops (Output full) rather than lose lava.
     * Once a Fluid Storage Server is added the tank empties into it and the rack runs on.
     */
    @GameTest(template = "empty", batch = "fluid_machines_full", timeoutTicks = 1200)
    public static void fluidOutputWaitsForRoom(GameTestHelper h) {
        build(h, false);
        int capacity = RackmountConfig.MACHINE_FLUID_OUTPUT_MB.get();
        Probe probe = new Probe();
        h.startSequence()
                .thenWaitUntil(() -> ready(h))
                .thenExecute(() -> {
                    RackmountConfig.MACHINE_FLUID_OUTPUT_MB.set(250); // two operations' lava
                    rack(h).setFluid(WATER, 1_000);
                    rack(h).slots().setItem(MachineRackBlockEntity.SERVER, server());
                    rack(h).slots().setItem(MachineRackBlockEntity.FIRST_INPUT, new ItemStack(Items.SAND, 5));
                })
                .thenWaitUntil(() -> h.assertTrue(count(h, Items.CLAY_BALL) == 2, "clay: " + count(h, Items.CLAY_BALL)))
                .thenIdle(60)
                .thenExecute(() -> {
                    h.assertTrue(count(h, Items.CLAY_BALL) == 2, "ran with a full output tank");
                    h.assertTrue(rack(h).fluidOutAmount() == 200, "output tank holds " + rack(h).fluidOutAmount());
                    h.assertTrue(rack(h).fluidAmount() == 500, "fluid tank holds " + rack(h).fluidAmount());
                    h.assertTrue(rack(h).status() == MachineStatus.OUTPUT_FULL, "status " + rack(h).status());
                    StorageRackBlockEntity storage = h.getBlockEntity(STORAGE);
                    storage.slots().setItem(1, fluidServer());
                })
                .thenWaitUntil(() -> h.assertTrue(count(h, Items.CLAY_BALL) == 4, "clay: " + count(h, Items.CLAY_BALL)))
                .thenWaitUntil(() -> probe.expect(h, stored(LAVA), v -> v == 4 * LAVA_PER_OP, "all lava should be in storage"))
                .thenExecute(() -> {
                    h.assertTrue(rack(h).fluidAmount() == 0, "fluid tank holds " + rack(h).fluidAmount());
                    h.assertTrue(count(h, Items.SAND) == 1, "sand left: " + count(h, Items.SAND));
                })
                .thenWaitUntil(() -> h.assertTrue(rack(h).status() == MachineStatus.NO_FLUID, "status " + rack(h).status()))
                .thenExecute(() -> RackmountConfig.MACHINE_FLUID_OUTPUT_MB.set(capacity))
                .thenSucceed();
        h.onEachTick(() -> {
            if (h.getTick() > 1_100) {
                RackmountConfig.MACHINE_FLUID_OUTPUT_MB.set(capacity); // never leave the test value behind
            }
        });
    }

    // ---- dupe test of the fluid paths (CLAUDE.md rule 5) --------------------------------------------

    /**
     * Water and lava move between storage, the rack's two tanks and the recipe while the server is
     * taken out and put back at random and storage gets more water. Every tick: water outside storage
     * (read when the check starts) plus storage plus what was used must never exceed what there was,
     * and lava never more than the operations made; once it settles both must be exact.
     */
    @GameTest(template = "empty", batch = "fluid_machines", timeoutTicks = 2400)
    public static void noMachineFluidDupe(GameTestHelper h) {
        build(h, true);
        Random random = new Random(11);
        long[] total = {3_000};
        boolean[] running = {false};
        long[] worstWater = {0};
        long[] worstLava = {0};
        @SuppressWarnings("unchecked")
        CompletableFuture<long[]>[] pending = new CompletableFuture[1];
        long[][] atQuery = {new long[2]};
        long[] limitAtQuery = {0};
        h.onEachTick(() -> {
            if (!running[0]) {
                return;
            }
            if (random.nextInt(50) == 0) {
                Container c = rack(h).slots();
                if (c.getItem(MachineRackBlockEntity.SERVER).isEmpty()) {
                    c.setItem(MachineRackBlockEntity.SERVER, server());
                } else {
                    c.removeItemNoUpdate(MachineRackBlockEntity.SERVER);
                }
            }
            if (random.nextInt(80) == 0) {
                long n = 100 + random.nextInt(900);
                total[0] += n;
                store(h, WATER, n);
            }
            if (pending[0] != null && pending[0].isDone()) {
                long[] s = pending[0].join();
                // Water: what was outside when asked, plus storage; never more than all there was by then.
                worstWater[0] = Math.max(worstWater[0], atQuery[0][0] + s[0] - limitAtQuery[0]);
                // Lava: in the output tank plus storage; never more than the clay balls (read after) made.
                worstLava[0] = Math.max(worstLava[0], atQuery[0][1] + s[1] - LAVA_PER_OP * count(h, Items.CLAY_BALL));
                pending[0] = null;
            }
            if (pending[0] == null) {
                atQuery[0] = new long[] {
                        rack(h).fluidAmount() + WATER_PER_OP * count(h, Items.CLAY_BALL),
                        rack(h).fluidOutAmount()};
                limitAtQuery[0] = total[0];
                pending[0] = query(h, n -> new long[] {stored(WATER).apply(n), stored(LAVA).apply(n)});
            }
        });
        h.startSequence()
                .thenWaitUntil(() -> ready(h))
                .thenExecute(() -> {
                    store(h, WATER, total[0]);
                    rack(h).slots().setItem(MachineRackBlockEntity.SERVER, server());
                    rack(h).slots().setItem(MachineRackBlockEntity.FIRST_INPUT, new ItemStack(Items.SAND, 64));
                })
                .thenIdle(5)
                .thenExecute(() -> running[0] = true)
                .thenIdle(1_200)
                .thenExecute(() -> {
                    running[0] = false;
                    h.assertTrue(worstWater[0] <= 0, "water was duplicated: " + worstWater[0] + " mB too much");
                    h.assertTrue(worstLava[0] <= 0, "lava was duplicated: " + worstLava[0] + " mB too much");
                    h.assertTrue(count(h, Items.CLAY_BALL) > 3, "hardly ran: " + count(h, Items.CLAY_BALL) + " clay balls");
                    rack(h).slots().removeItemNoUpdate(MachineRackBlockEntity.SERVER); // tanks go home
                })
                .thenWaitUntil(() -> h.assertTrue(rack(h).fluidAmount() == 0 && rack(h).fluidOutAmount() == 0,
                        "not settled: tanks " + rack(h).fluidAmount() + " / " + rack(h).fluidOutAmount()))
                .thenWaitUntil(new Runnable() {
                    private final Probe probe = new Probe();

                    @Override
                    public void run() {
                        int clay = count(h, Items.CLAY_BALL);
                        h.assertTrue(clay + count(h, Items.SAND) == 64, "sand + clay should be 64");
                        probe.expect(h, stored(WATER), v -> v + WATER_PER_OP * clay == total[0],
                                "storage + used water should be " + total[0] + " (clay " + clay + ")");
                    }
                })
                .thenWaitUntil(new Runnable() {
                    private final Probe probe = new Probe();

                    @Override
                    public void run() {
                        int clay = count(h, Items.CLAY_BALL);
                        probe.expect(h, stored(LAVA), v -> v == LAVA_PER_OP * clay, "lava should be " + LAVA_PER_OP * clay);
                    }
                })
                .thenSucceed();
    }
}
