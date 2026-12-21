package dev.rackmount.gametest;

import dev.rackmount.Rackmount;
import dev.rackmount.content.RackmountBlocks;
import dev.rackmount.content.RackmountItems;
import dev.rackmount.content.block.InterfaceRackBlock;
import dev.rackmount.content.blockentity.InterfaceRackBlockEntity;
import dev.rackmount.content.blockentity.InterfaceRackBlockEntity.Stock;
import dev.rackmount.content.blockentity.ServerSlotState;
import dev.rackmount.content.blockentity.StorageRackBlockEntity;
import dev.rackmount.core.storage.NetworkStorage;
import dev.rackmount.core.storage.StorageTransaction;
import dev.rackmount.storage.FluidKey;
import dev.rackmount.storage.ItemKey;
import dev.rackmount.world.InterfaceWork;
import dev.rackmount.world.NetworkManager;
import dev.rackmount.world.RuntimeService;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.Container;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.capability.IFluidHandler;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.items.IItemHandler;

/**
 * Phase 7 acceptance tests (DESIGN.md §15): hopper → Interface → storage; storage → Interface →
 * chest; a failed insert rolls back. Plus fluids, an import that waits for storage, saving the
 * rack, and a dupe test of every Interface path (CLAUDE.md rule 5).
 *
 * <p>Layout: Controller, Storage Rack, Interface Rack in a row going east; the Interface faces east
 * into the target at x = 4; a hopper above it feeds it.
 */
@GameTestHolder(Rackmount.MOD_ID)
@PrefixGameTestTemplate(false)
public final class InterfaceGameTests {

    private static final BlockPos CONTROLLER = new BlockPos(1, 1, 1);
    private static final BlockPos STORAGE = new BlockPos(2, 1, 1);
    private static final BlockPos INTERFACE = new BlockPos(3, 1, 1);
    private static final BlockPos TARGET = new BlockPos(4, 1, 1);
    private static final BlockPos HOPPER = new BlockPos(3, 2, 1);

    private InterfaceGameTests() {
    }

    // ---- helpers ---------------------------------------------------------------------------------

    private static void build(GameTestHelper h, boolean server) {
        h.setBlock(CONTROLLER, RackmountBlocks.CONTROLLER.get());
        h.setBlock(STORAGE, RackmountBlocks.STORAGE_RACK.get());
        placeInterface(h);
        RuntimeGameTests.powerEachTick(h, CONTROLLER);
        if (server) {
            storage(h).slots().setItem(0, new ItemStack(RackmountItems.STORAGE_SERVERS.get(0).get()));
            storage(h).slots().setItem(1, new ItemStack(RackmountItems.STORAGE_SERVERS.get(4).get()));
        }
    }

    private static void placeInterface(GameTestHelper h) {
        BlockState state = RackmountBlocks.INTERFACE_RACK.get().defaultBlockState()
                .setValue(InterfaceRackBlock.FACING, Direction.EAST);
        h.setBlock(INTERFACE, state);
    }

    private static StorageRackBlockEntity storage(GameTestHelper h) {
        return h.getBlockEntity(STORAGE);
    }

    private static InterfaceRackBlockEntity iface(GameTestHelper h) {
        return h.getBlockEntity(INTERFACE);
    }

    private static void ready(GameTestHelper h) {
        h.assertTrue(NetworkManager.get(h.getLevel()).power(h.absolutePos(CONTROLLER)).map(p -> p.online()).orElse(false),
                "network not online yet");
        h.assertTrue(storage(h).slotState(0) == ServerSlotState.MOUNTED, "item server not mounted");
        h.assertTrue(storage(h).slotState(1) == ServerSlotState.MOUNTED, "fluid server not mounted");
        h.assertBlockProperty(INTERFACE, dev.rackmount.content.block.RackStatus.PROPERTY,
                dev.rackmount.content.block.RackStatus.ONLINE);
    }

    private static ItemKey key(Item item) {
        return new ItemKey(item, DataComponentPatch.EMPTY);
    }

    private static FluidKey water() {
        return FluidKey.of(new FluidStack(Fluids.WATER, 1));
    }

    private static RuntimeService service(GameTestHelper h) {
        return RuntimeService.get(h.getLevel().getServer());
    }

    /** Puts {@code n} of {@code item} into the network's storage (test setup). */
    private static CompletableFuture<Long> store(GameTestHelper h, Item item, long n) {
        var host = NetworkManager.get(h.getLevel()).host(h.absolutePos(CONTROLLER)).orElseThrow();
        return service(h).query(host, net -> net.accessibleItems().map(s -> insert(s, key(item), n)).orElse(0L));
    }

    private static <K> long insert(NetworkStorage<K> storage, K key, long n) {
        StorageTransaction<K> tx = storage.begin();
        long moved = tx.reserveInsertUpTo(key, n).commit();
        tx.commit();
        return moved;
    }

    private static void expectStored(GameTestHelper h, StorageGameTests.Probe<Long> probe, Item item, long n) {
        probe.expect(h, CONTROLLER, net -> net.accessibleItems().map(s -> s.available(key(item))).orElse(-1L),
                v -> v == n, "storage should hold " + n + " " + item);
    }

    private static void expectStoredFluid(GameTestHelper h, StorageGameTests.Probe<Long> probe, long mb) {
        probe.expect(h, CONTROLLER, net -> net.accessibleFluids().map(s -> s.available(water())).orElse(-1L),
                v -> v == mb, "storage should hold " + mb + " mB water");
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

    private static Container chest(GameTestHelper h) {
        return (Container) h.getBlockEntity(TARGET);
    }

    private static void expectChest(GameTestHelper h, Item item, int n) {
        int c = count(chest(h), item);
        h.assertTrue(c == n, "chest has " + c + " " + item + ", expected " + n);
    }

    private static void quiet(GameTestHelper h) {
        int busy = NetworkManager.get(h.getLevel()).interfaceTransfers(h.absolutePos(CONTROLLER)).orElse(-1);
        h.assertTrue(busy == 0, "interface transfers in transit: " + busy);
    }

    // ---- acceptance: hopper → interface → storage ------------------------------------------------

    @GameTest(template = "empty", batch = "interface7", timeoutTicks = 400)
    public static void hopperToInterfaceToStorage(GameTestHelper h) {
        build(h, true);
        StorageGameTests.Probe<Long> probe = new StorageGameTests.Probe<>();
        h.startSequence()
                .thenWaitUntil(() -> ready(h))
                .thenExecute(() -> {
                    h.setBlock(HOPPER, Blocks.HOPPER); // faces down into the interface
                    ((Container) h.getBlockEntity(HOPPER)).setItem(0, new ItemStack(Items.COBBLESTONE, 20));
                })
                .thenWaitUntil(() -> expectStored(h, probe, Items.COBBLESTONE, 20))
                .thenExecute(() -> {
                    h.assertTrue(((Container) h.getBlockEntity(HOPPER)).isEmpty(), "hopper not empty");
                    h.assertFalse(iface(h).hasImports(), "buffer not empty");
                })
                .thenSucceed();
    }

    // ---- acceptance: storage → interface → chest ------------------------------------------------

    @GameTest(template = "empty", batch = "interface7", timeoutTicks = 600)
    public static void storageToInterfaceToChest(GameTestHelper h) {
        build(h, true);
        h.setBlock(TARGET, Blocks.CHEST);
        StorageGameTests.Probe<Long> probe = new StorageGameTests.Probe<>();
        h.startSequence()
                .thenWaitUntil(() -> ready(h))
                .thenExecute(() -> {
                    store(h, Items.IRON_INGOT, 100);
                    store(h, Items.DIRT, 30);
                })
                .thenWaitUntil(() -> expectStored(h, probe, Items.IRON_INGOT, 100))
                // Keep 20 iron in the chest.
                .thenExecute(() -> iface(h).setStock(0, new Stock(new ItemStack(Items.IRON_INGOT), 20, false, false)))
                .thenWaitUntil(() -> expectChest(h, Items.IRON_INGOT, 20))
                .thenWaitUntil(() -> expectStored(h, probe, Items.IRON_INGOT, 80))
                .thenIdle(40)
                .thenExecute(() -> expectChest(h, Items.IRON_INGOT, 20)) // no more than asked
                // Take 5 out: refilled to 20.
                .thenExecute(() -> chest(h).removeItem(firstSlot(chest(h), Items.IRON_INGOT), 5))
                .thenWaitUntil(() -> expectChest(h, Items.IRON_INGOT, 20))
                .thenWaitUntil(() -> expectStored(h, probe, Items.IRON_INGOT, 75))
                // Push all dirt.
                .thenExecute(() -> iface(h).setStock(1, new Stock(new ItemStack(Items.DIRT), 0, true, false)))
                .thenWaitUntil(() -> expectChest(h, Items.DIRT, 30))
                .thenWaitUntil(() -> expectStored(h, probe, Items.DIRT, 0))
                .thenSucceed();
    }

    private static int firstSlot(Container c, Item item) {
        for (int i = 0; i < c.getContainerSize(); i++) {
            if (c.getItem(i).is(item)) {
                return i;
            }
        }
        throw new GameTestAssertException("no " + item);
    }

    // ---- acceptance: a failed insert rolls back --------------------------------------------------

    /** The chest fills up between planning the export and delivering it: everything goes back. */
    @GameTest(template = "empty", batch = "interface7", timeoutTicks = 600)
    public static void failedExportRollsBack(GameTestHelper h) {
        build(h, true);
        h.setBlock(TARGET, Blocks.CHEST);
        StorageGameTests.Probe<Long> probe = new StorageGameTests.Probe<>();
        BlockPos at = h.absolutePos(INTERFACE);
        int[] fired = new int[1];
        h.startSequence()
                .thenWaitUntil(() -> ready(h))
                .thenExecute(() -> store(h, Items.IRON_INGOT, 64))
                .thenWaitUntil(() -> expectStored(h, probe, Items.IRON_INGOT, 64))
                .thenExecute(() -> {
                    InterfaceWork.beforeDeliver = pos -> {
                        if (pos.equals(at) && fired[0]++ == 0) {
                            Container c = chest(h);
                            for (int i = 0; i < c.getContainerSize(); i++) {
                                c.setItem(i, new ItemStack(Items.STONE, 64));
                            }
                        }
                    };
                    iface(h).setStock(0, new Stock(new ItemStack(Items.IRON_INGOT), 32, false, false));
                })
                .thenWaitUntil(() -> h.assertTrue(fired[0] > 0, "export never delivered"))
                .thenWaitUntil(() -> quiet(h))
                .thenWaitUntil(() -> expectStored(h, probe, Items.IRON_INGOT, 64))
                .thenExecute(() -> {
                    expectChest(h, Items.IRON_INGOT, 0);
                    h.assertFalse(iface(h).hasImports(), "the rolled-back items ended in the buffer, not storage");
                })
                .thenExecute(() -> InterfaceWork.beforeDeliver = null)
                .thenSucceed();
    }

    /** No storage yet: imports wait in the buffer, then flow in once a server is mounted. */
    @GameTest(template = "empty", batch = "interface7", timeoutTicks = 600)
    public static void importWaitsForStorage(GameTestHelper h) {
        build(h, false);
        StorageGameTests.Probe<Long> probe = new StorageGameTests.Probe<>();
        h.startSequence()
                .thenWaitUntil(() -> h.assertBlockProperty(INTERFACE, dev.rackmount.content.block.RackStatus.PROPERTY,
                        dev.rackmount.content.block.RackStatus.ONLINE))
                .thenExecute(() -> {
                    h.setBlock(HOPPER, Blocks.HOPPER);
                    Container hopper = (Container) h.getBlockEntity(HOPPER);
                    hopper.setItem(0, new ItemStack(Items.COBBLESTONE, 20)); // a hopper moves one item per 8 ticks
                })
                .thenIdle(200)
                .thenWaitUntil(() -> quiet(h))
                .thenExecute(() -> {
                    int buffered = count(iface(h).bufferView(), Items.COBBLESTONE);
                    h.assertTrue(buffered > 0, "nothing buffered");
                    int inHopper = count((Container) h.getBlockEntity(HOPPER), Items.COBBLESTONE);
                    h.assertTrue(buffered + inHopper == 20, "items lost or doubled: " + buffered + " + " + inHopper);
                    storage(h).slots().setItem(0, new ItemStack(RackmountItems.STORAGE_SERVERS.get(0).get()));
                })
                .thenWaitUntil(() -> expectStored(h, probe, Items.COBBLESTONE, 20))
                .thenExecute(() -> h.assertFalse(iface(h).hasImports(), "buffer not empty"))
                .thenSucceed();
    }

    // ---- fluids ----------------------------------------------------------------------------------

    @GameTest(template = "empty", batch = "interface7", timeoutTicks = 600)
    public static void fluidsInAndOut(GameTestHelper h) {
        build(h, true);
        h.setBlock(TARGET, Blocks.CAULDRON);
        StorageGameTests.Probe<Long> probe = new StorageGameTests.Probe<>();
        h.startSequence()
                .thenWaitUntil(() -> ready(h))
                .thenExecute(() -> {
                    IFluidHandler in = h.getLevel().getCapability(Capabilities.FluidHandler.BLOCK, h.absolutePos(INTERFACE), Direction.UP);
                    h.assertTrue(in != null, "no fluid handler");
                    int filled = in.fill(new FluidStack(Fluids.WATER, 3000), IFluidHandler.FluidAction.EXECUTE);
                    h.assertTrue(filled == 3000, "filled " + filled);
                    h.assertTrue(in.fill(new FluidStack(Fluids.LAVA, 1000), IFluidHandler.FluidAction.SIMULATE) == 0,
                            "a second fluid was accepted");
                    h.assertTrue(in.drain(1000, IFluidHandler.FluidAction.SIMULATE).isEmpty(), "the buffer can be drained");
                })
                .thenWaitUntil(() -> expectStoredFluid(h, probe, 3000))
                .thenExecute(() -> iface(h).setStock(0, new Stock(new ItemStack(Items.WATER_BUCKET), 1000, false, true)))
                .thenWaitUntil(() -> h.assertBlockPresent(Blocks.WATER_CAULDRON, TARGET))
                .thenWaitUntil(() -> expectStoredFluid(h, probe, 2000))
                .thenIdle(40)
                .thenWaitUntil(() -> expectStoredFluid(h, probe, 2000))
                .thenSucceed();
    }

    // ---- saving ----------------------------------------------------------------------------------

    @GameTest(template = "empty", batch = "interface7")
    public static void bufferAndSettingsAreSaved(GameTestHelper h) {
        placeInterface(h); // no network: nothing flushes the buffer
        InterfaceRackBlockEntity rack = iface(h);
        IItemHandler in = rack.itemHandler();
        in.insertItem(0, new ItemStack(Items.DIAMOND, 7), false);
        rack.giveBack(new ItemStack(Items.COBBLESTONE, 64));
        for (int i = 0; i < 10; i++) {
            rack.giveBack(new ItemStack(Items.STONE, 64)); // more than the buffer: overflow
        }
        rack.fluidHandler().fill(new FluidStack(Fluids.WATER, 1234), IFluidHandler.FluidAction.EXECUTE);
        dev.rackmount.storage.ChemicalKey gas = dev.rackmount.storage.ChemicalKey.of("rackmount:test_gas");
        h.assertTrue(rack.insertChemical(gas, 321, false) == 321, "chemical buffer refused");
        rack.setStock(3, new Stock(new ItemStack(Items.IRON_INGOT), 42, true, false));
        rack.setStock(4, new Stock(new ItemStack(Items.LAVA_BUCKET), 500, false, true));
        var registries = h.getLevel().registryAccess();
        CompoundTag tag = rack.saveWithFullMetadata(registries);
        BlockEntity loaded = BlockEntity.loadStatic(rack.getBlockPos(), rack.getBlockState(), tag, registries);
        if (!(loaded instanceof InterfaceRackBlockEntity copy)) {
            throw new GameTestAssertException("did not load");
        }
        List<ItemStack> items = copy.takeItems();
        long diamonds = items.stream().filter(s -> s.is(Items.DIAMOND)).mapToInt(ItemStack::getCount).sum();
        long stone = items.stream().filter(s -> s.is(Items.STONE)).mapToInt(ItemStack::getCount).sum();
        long cobble = items.stream().filter(s -> s.is(Items.COBBLESTONE)).mapToInt(ItemStack::getCount).sum();
        h.assertTrue(diamonds == 7 && stone == 640 && cobble == 64, "buffer " + diamonds + "/" + stone + "/" + cobble);
        h.assertTrue(copy.bufferedFluidAmount() == 1234, "fluid " + copy.bufferedFluidAmount());
        h.assertTrue(copy.bufferedChemical().equals(java.util.Optional.of(gas)) && copy.bufferedChemicalAmount() == 321,
                "chemical " + copy.bufferedChemical() + " " + copy.bufferedChemicalAmount());
        Stock s3 = copy.stock(3);
        Stock s4 = copy.stock(4);
        h.assertTrue(s3.filter().is(Items.IRON_INGOT) && s3.amount() == 42 && s3.pushAll() && !s3.fluid(), "stock 3 " + s3);
        h.assertTrue(s4.fluid() && s4.amount() == 500 && s4.fluidKey().isPresent(), "stock 4 " + s4);
        h.succeed();
    }

    // ---- dupe test (CLAUDE.md rule 5) ------------------------------------------------------------

    /**
     * For 600 ticks a "player" keeps taking items out of the chest, feeding them back in through
     * the import side, changing the stock amount, and now and then breaks the Interface Rack
     * (picking up its drops) and places it again. At the end, storage + chest + held + buffer +
     * dropped items equal what there was at the start.
     */
    @GameTest(template = "empty", batch = "interface7", timeoutTicks = 1600)
    public static void noDupeThroughInterface(GameTestHelper h) {
        build(h, true);
        h.setBlock(TARGET, Blocks.CHEST);
        int total = 500;
        int[] held = new int[1];
        boolean[] running = new boolean[1];
        Random random = new Random(7);
        StorageGameTests.Probe<Long> probe = new StorageGameTests.Probe<>();
        long[] stored = new long[1];
        h.onEachTick(() -> {
            if (!running[0]) {
                return;
            }
            int roll = random.nextInt(100);
            if (roll < 30) { // take some out of the chest
                Container c = chest(h);
                int slot = random.nextInt(c.getContainerSize());
                if (c.getItem(slot).is(Items.COBBLESTONE)) {
                    held[0] += c.removeItem(slot, 1 + random.nextInt(c.getItem(slot).getCount())).getCount();
                }
            } else if (roll < 60) { // feed some back through the import side
                if (held[0] > 0 && h.getLevel().getBlockEntity(h.absolutePos(INTERFACE)) instanceof InterfaceRackBlockEntity r) {
                    int n = Math.min(held[0], 1 + random.nextInt(64));
                    ItemStack left = r.itemHandler().insertItem(random.nextInt(InterfaceRackBlockEntity.BUFFER_SLOTS),
                            new ItemStack(Items.COBBLESTONE, n), false);
                    held[0] -= n - left.getCount();
                }
            } else if (roll < 75) { // change the stock
                if (h.getLevel().getBlockEntity(h.absolutePos(INTERFACE)) instanceof InterfaceRackBlockEntity r) {
                    r.setStock(0, new Stock(new ItemStack(Items.COBBLESTONE), random.nextInt(200), random.nextInt(4) == 0, false));
                }
            } else if (roll < 77) { // break it and pick up the drops, or place it again
                if (h.getLevel().getBlockEntity(h.absolutePos(INTERFACE)) instanceof InterfaceRackBlockEntity r) {
                    // Fill its buffer first (imports leave only next tick), so breaking it has to drop them.
                    for (int i = 0; i < InterfaceRackBlockEntity.BUFFER_SLOTS && held[0] > 0; i++) {
                        int n = Math.min(held[0], 16);
                        held[0] -= n - r.itemHandler().insertItem(i, new ItemStack(Items.COBBLESTONE, n), false).getCount();
                    }
                    h.getLevel().destroyBlock(h.absolutePos(INTERFACE), true);
                    held[0] += pickUp(h);
                } else {
                    placeInterface(h);
                }
            }
        });
        h.startSequence()
                .thenWaitUntil(() -> ready(h))
                .thenExecute(() -> store(h, Items.COBBLESTONE, total))
                .thenWaitUntil(() -> expectStored(h, probe, Items.COBBLESTONE, total))
                .thenExecute(() -> running[0] = true)
                .thenIdle(600)
                .thenExecute(() -> {
                    running[0] = false;
                    if (!(h.getLevel().getBlockEntity(h.absolutePos(INTERFACE)) instanceof InterfaceRackBlockEntity)) {
                        placeInterface(h);
                    }
                    iface(h).setStock(0, Stock.EMPTY);
                })
                .thenWaitUntil(() -> quiet(h))
                .thenIdle(5)
                .thenWaitUntil(() -> {
                    quiet(h);
                    h.assertFalse(iface(h).hasImports(), "buffer not empty yet");
                })
                .thenWaitUntil(() -> probe.expect(h, CONTROLLER,
                        net -> net.accessibleItems().map(s -> s.available(key(Items.COBBLESTONE))).orElse(-1L),
                        v -> {
                            stored[0] = v;
                            return v >= 0;
                        }, "storage count"))
                .thenExecute(() -> {
                    int dropped = pickUp(h);
                    long sum = stored[0] + count(chest(h), Items.COBBLESTONE) + held[0] + dropped;
                    if (sum != total) {
                        throw new GameTestAssertException("items not conserved: storage " + stored[0] + " + chest "
                                + count(chest(h), Items.COBBLESTONE) + " + held " + held[0] + " + dropped " + dropped
                                + " = " + sum + ", expected " + total);
                    }
                })
                .thenSucceed();
    }

    /** Removes cobblestone item entities in the test area and returns how many items they held. */
    private static int pickUp(GameTestHelper h) {
        AABB box = new AABB(h.absolutePos(new BlockPos(-2, -1, -2)).getCenter(), h.absolutePos(new BlockPos(10, 6, 10)).getCenter());
        int n = 0;
        for (ItemEntity e : h.getLevel().getEntitiesOfClass(ItemEntity.class, box)) {
            if (e.getItem().is(Items.COBBLESTONE)) {
                n += e.getItem().getCount();
            }
            if (e.getItem().is(Items.COBBLESTONE) || e.getItem().is(RackmountItems.INTERFACE_RACK.get())) {
                e.discard();
            }
        }
        return n;
    }

    // ---- chunks: a running network never keeps a chunk loaded (DESIGN.md §4) ---------------------------

    /** Chunk loads seen since the listener was added, by chunk (ChunkEvent.Load may fire off-thread). */
    private static final java.util.Map<Long, Integer> CHUNK_LOADS = new java.util.concurrent.ConcurrentHashMap<>();
    private static boolean listening;

    private static void listenForChunkLoads() {
        if (!listening) {
            listening = true;
            net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(
                    (net.neoforged.neoforge.event.level.ChunkEvent.Load e) ->
                            CHUNK_LOADS.merge(e.getChunk().getPos().toLong(), 1, Integer::sum));
        }
    }

    /**
     * An Interface Rack six chunks from the Controller (outside every chunk the test keeps loaded):
     * once its chunk unloads, the network treats it as absent and never loads it again. Found in the
     * debug pass: per-tick lookups added a load ticket each tick, so such a chunk never unloaded.
     */
    @GameTest(template = "empty", batch = "unload", timeoutTicks = 1200)
    public static void farRackChunkUnloadsAndStaysUnloaded(GameTestHelper h) {
        listenForChunkLoads();
        BlockPos far = new BlockPos(97, 1, 1);
        // Keep the whole line loaded while the network forms; released once the far rack is online.
        java.util.Set<net.minecraft.world.level.ChunkPos> forced = new java.util.LinkedHashSet<>();
        for (int x = 0; x <= far.getX(); x += 8) {
            forced.add(new net.minecraft.world.level.ChunkPos(h.absolutePos(new BlockPos(x, 1, 1))));
        }
        forced.add(new net.minecraft.world.level.ChunkPos(h.absolutePos(far)));
        java.util.Set<net.minecraft.world.level.ChunkPos> added = new java.util.LinkedHashSet<>();
        for (var c : forced) {
            if (h.getLevel().setChunkForced(c.x, c.z, true)) {
                added.add(c); // the test's own chunks are already forced by the framework: leave those
            }
        }
        h.setBlock(CONTROLLER, RackmountBlocks.CONTROLLER.get());
        for (int x = 2; x < far.getX(); x++) {
            h.setBlock(new BlockPos(x, 1, 1), RackmountBlocks.cable(dev.rackmount.core.network.NodeColor.NONE));
        }
        h.setBlock(far, RackmountBlocks.INTERFACE_RACK.get().defaultBlockState().setValue(InterfaceRackBlock.FACING, Direction.EAST));
        RuntimeGameTests.powerEachTick(h, CONTROLLER);
        BlockPos farAbs = h.absolutePos(far);
        long farChunk = new net.minecraft.world.level.ChunkPos(farAbs).toLong();
        int[] loadsBefore = {0};
        h.startSequence()
                .thenWaitUntil(() -> h.assertBlockProperty(far, dev.rackmount.content.block.RackStatus.PROPERTY,
                        dev.rackmount.content.block.RackStatus.ONLINE))
                .thenExecute(() -> added.forEach(c -> h.getLevel().setChunkForced(c.x, c.z, false)))
                .thenWaitUntil(() -> h.assertFalse(h.getLevel().isLoaded(farAbs), "the far rack's chunk is still loaded"))
                .thenExecute(() -> loadsBefore[0] = CHUNK_LOADS.getOrDefault(farChunk, 0))
                .thenIdle(100)
                .thenExecute(() -> {
                    int loads = CHUNK_LOADS.getOrDefault(farChunk, 0) - loadsBefore[0];
                    h.assertTrue(loads == 0, "the far chunk was loaded again " + loads + " times");
                    h.assertFalse(h.getLevel().isLoaded(farAbs), "the far chunk is loaded again");
                    // The line is outside the test's area, which is all the framework clears.
                    for (int x = 2; x <= far.getX(); x++) {
                        h.setBlock(new BlockPos(x, 1, 1), net.minecraft.world.level.block.Blocks.AIR);
                    }
                })
                .thenSucceed();
    }
}
