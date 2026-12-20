package dev.rackmount.gametest;

import dev.rackmount.Rackmount;
import dev.rackmount.content.RackmountBlocks;
import dev.rackmount.core.network.NodeColor;
import dev.rackmount.core.runtime.NetworkHost;
import dev.rackmount.core.storage.Reservation;
import dev.rackmount.core.storage.StorageTransaction;
import dev.rackmount.storage.ItemKey;
import dev.rackmount.world.NetworkManager;
import dev.rackmount.world.RackNetwork;
import dev.rackmount.world.RuntimeService;
import dev.rackmount.world.StorageRegistry;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import net.minecraft.core.BlockPos;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.energy.IEnergyStorage;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * Phase 3 acceptance tests (DESIGN.md §15): 100 networks without main-thread waits, and an exact
 * save/load round-trip. Tests never block the main thread: they start queries and poll the futures.
 */
@GameTestHolder(Rackmount.MOD_ID)
@PrefixGameTestTemplate(false)
public final class RuntimeGameTests {

    private RuntimeGameTests() {
    }

    private static RuntimeService service(GameTestHelper h) {
        return RuntimeService.get(h.getLevel().getServer());
    }

    private static NetworkManager manager(GameTestHelper h) {
        return NetworkManager.get(h.getLevel());
    }

    /** Feeds the Controller at {@code controller} every tick, so its network stays online. */
    public static void powerEachTick(GameTestHelper h, BlockPos controller) {
        h.onEachTick(() -> {
            if (NetworkManager.get(h.getLevel()).host(h.absolutePos(controller)).isPresent()) {
                IEnergyStorage e = h.getLevel().getCapability(Capabilities.EnergyStorage.BLOCK, h.absolutePos(controller), null);
                if (e != null) {
                    e.receiveEnergy(10_000, false);
                }
            }
        });
    }

    /** Asserts the network at the controller is running and online. */
    private static void online(GameTestHelper h, int x, int y, int z) {
        h.assertTrue(NetworkManager.get(h.getLevel()).power(h.absolutePos(new BlockPos(x, y, z)))
                .map(p -> p.online()).orElse(false), "network not online yet");
    }
    private static NetworkHost<RackNetwork> host(GameTestHelper h, int x, int y, int z) {
        return manager(h).host(h.absolutePos(new BlockPos(x, y, z)))
                .orElseThrow(() -> new GameTestAssertException("no running network at " + x + "," + y + "," + z));
    }

    /**
     * A failed thenExecute step only marks the test failed; the sequence still runs the next step in
     * the same tick, so a future that was never created must fail the test, not crash the server.
     */
    private static <T> T done(CompletableFuture<T> f, String what) {
        if (f == null) {
            throw new GameTestAssertException(what + " was never requested (an earlier step failed)");
        }
        if (!f.isDone()) {
            throw new GameTestAssertException("waiting for " + what);
        }
        return f.join();
    }

    private static ItemKey key(Item item) {
        return new ItemKey(item, DataComponentPatch.EMPTY);
    }

    // ---- acceptance: 100 networks, no main-thread waits ------------------------------------------

    @GameTest(template = "empty_large", batch = "stress", timeoutTicks = 400)
    public static void hundredNetworksRunOffTheMainThread(GameTestHelper h) {
        List<BlockPos> controllers = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            for (int j = 0; j < 10; j++) {
                BlockPos pos = new BlockPos(1 + 2 * i, 1, 1 + 2 * j); // never adjacent: 100 separate networks
                h.setBlock(pos, RackmountBlocks.CONTROLLER.get());
                controllers.add(pos);
            }
        }
        List<NetworkHost<RackNetwork>> hosts = new ArrayList<>();
        CountDownLatch release = new CountDownLatch(1);
        List<CompletableFuture<Integer>> probes = new ArrayList<>();
        List<CompletableFuture<long[]>> stats = new ArrayList<>();
        List<CompletableFuture<String>> threads = new ArrayList<>();
        long[] requestTick = new long[1];
        h.startSequence()
                .thenWaitUntil(() -> {
                    hosts.clear();
                    for (BlockPos c : controllers) {
                        hosts.add(host(h, c.getX(), c.getY(), c.getZ()));
                    }
                })
                .thenExecute(() -> {
                    // Freeze every network thread. All freezes end at one shared deadline, so a main
                    // thread that waits on networks stalls for seconds instead of microseconds.
                    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                    service(h).resetMainThreadStats(); // measure the frozen ticks, not the 100-network rebuild
                    for (NetworkHost<RackNetwork> host : hosts) {
                        service(h).post(host, s -> {
                            try {
                                release.await(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                            }
                        });
                        probes.add(service(h).query(host, s -> 1));
                    }
                })
                .thenIdle(20)
                .thenExecute(() -> {
                    long frozen = probes.stream().filter(f -> !f.isDone()).count();
                    long[] main = service(h).mainThreadNanos();
                    release.countDown();
                    // A server tick is 50 ms. Rackmount's whole main-thread share must stay tiny even
                    // while every network thread is stuck.
                    h.assertTrue(main[0] < 20_000_000, "worst Rackmount main-thread time " + main[0] / 1000 + " µs per tick");
                    h.assertTrue(main[1] < 1_000_000, "mean Rackmount main-thread time " + main[1] / 1000 + " µs per tick");
                    h.assertTrue(frozen == probes.size(), "only " + frozen + " of 100 networks were still frozen; test proves nothing");
                })
                .thenWaitUntil(() -> {
                    for (CompletableFuture<Integer> p : probes) {
                        done(p, "network to thaw");
                    }
                })
                .thenExecute(() -> {
                    requestTick[0] = h.getLevel().getGameTime();
                    for (NetworkHost<RackNetwork> host : hosts) {
                        stats.add(service(h).tickStats(host));
                        threads.add(service(h).query(host, s -> host.isOwnerThread()
                                ? Thread.currentThread().getName() : "WRONG THREAD"));
                    }
                })
                .thenWaitUntil(() -> {
                    Set<String> names = new HashSet<>();
                    for (int i = 0; i < hosts.size(); i++) {
                        long[] s = done(stats.get(i), "tick stats");
                        // Caught up after the freeze: dropped ticks are fine, falling behind is not.
                        h.assertTrue(s[2] >= requestTick[0] - 1, "network " + i + " fell behind: tick " + s[2] + " < " + (requestTick[0] - 1));
                        String name = done(threads.get(i), "thread name");
                        h.assertTrue(name.startsWith("Rackmount-Network"), "network ran on " + name);
                        names.add(name);
                    }
                    int expected = Math.min(service(h).threadCount(), 100);
                    h.assertTrue(names.size() == expected, "networks used " + names.size() + " of " + expected + " threads");
                })
                .thenSucceed();
    }
    // ---- acceptance: save/load round-trip is exact -------------------------------------------------

    @GameTest(template = "empty", batch = "storage")
    public static void saveLoadRoundTripIsExact(GameTestHelper h) {
        HolderLookup.Provider registries = h.getLevel().registryAccess();
        StorageRegistry registry = service(h).registry();

        // Item keys with real components.
        DataComponentPatch sword = DataComponentPatch.builder()
                .set(DataComponents.CUSTOM_NAME, Component.literal("Round Trip"))
                .set(DataComponents.DAMAGE, 17)
                .set(DataComponents.ENCHANTMENTS, enchanted(h))
                .build();
        DataComponentPatch potion = DataComponentPatch.builder()
                .set(DataComponents.POTION_CONTENTS, new PotionContents(Potions.STRONG_HEALING))
                .build();
        ItemKey namedSword = new ItemKey(Items.DIAMOND_SWORD, sword);
        ItemKey healing = new ItemKey(Items.POTION, potion);

        UUID loose = UUID.randomUUID();
        Map<ItemKey, Long> looseContents = Map.of(
                key(Items.STONE), 64L,
                namedSword, 1L,
                healing, 3L,
                key(Items.COBBLESTONE), 9_000_000_000_000L);
        registry.setContents(loose, looseContents);

        UUID mounted = UUID.randomUUID();
        Map<ItemKey, Long> mountedStart = Map.of(key(Items.IRON_INGOT), 100L);
        registry.setContents(mounted, mountedStart);
        Map<ItemKey, Long> mountedExpected = new HashMap<>(mountedStart);
        mountedExpected.put(key(Items.IRON_INGOT), 100L - 40L);
        mountedExpected.put(namedSword, 2L);

        // An entry from a mod that is not installed: must survive untouched.
        UUID unknownUnit = UUID.randomUUID();
        CompoundTag unknownEntry = new CompoundTag();
        CompoundTag unknownKey = new CompoundTag();
        unknownKey.put("id", StringTag.valueOf("notinstalled:widget"));
        unknownEntry.put("key", unknownKey);
        unknownEntry.putLong("count", 5);

        h.setBlock(1, 1, 1, RackmountBlocks.CONTROLLER.get());
        h.setBlock(2, 1, 1, RackmountBlocks.cable(NodeColor.NONE));
        powerEachTick(h, new BlockPos(1, 1, 1));
        h.startSequence()
                .thenWaitUntil(() -> online(h, 1, 1, 1))
                .thenExecute(() -> {
                    NetworkHost<RackNetwork> host = host(h, 1, 1, 1);
                    h.assertTrue(service(h).mount(host, mounted, 1_000_000_000L, 63, 5), "mount refused");
                    // Change the mounted unit on its network thread, through a transaction.
                    service(h).post(host, s -> {
                        StorageTransaction<ItemKey> tx = s.items().begin();
                        Reservation<ItemKey> out = tx.reserveExtract(key(Items.IRON_INGOT), 40);
                        Reservation<ItemKey> in = tx.reserveInsert(namedSword, 2);
                        if (out == null || in == null) {
                            throw new IllegalStateException("reservation failed");
                        }
                        tx.commit();
                    });
                })
                .thenExecute(() -> {
                    // The save path: snapshots are collected inside save(), right before writing.
                    CompoundTag saved = registry.save(new CompoundTag(), registries);
                    ListTag units = saved.getList("units", CompoundTag.TAG_COMPOUND);
                    CompoundTag unknown = new CompoundTag();
                    unknown.putUUID("id", unknownUnit);
                    ListTag unknownItems = new ListTag();
                    unknownItems.add(unknownEntry.copy());
                    unknown.put("items", unknownItems);
                    units.add(unknown);

                    StorageRegistry reloaded = StorageRegistry.load(saved, registries);
                    h.assertTrue(reloaded.contents(loose).equals(looseContents),
                            "loose unit changed: " + reloaded.contents(loose));
                    h.assertTrue(reloaded.contents(mounted).equals(mountedExpected),
                            "mounted unit changed: " + reloaded.contents(mounted) + " expected " + mountedExpected);
                    h.assertTrue(reloaded.contents(unknownUnit).isEmpty(), "unknown item decoded?");
                    h.assertTrue(reloaded.undecodable(unknownUnit).equals(List.of(unknownEntry)), "unknown entry lost");

                    // Second round trip: same contents again, unknown entry still byte-identical.
                    StorageRegistry again = StorageRegistry.load(reloaded.save(new CompoundTag(), registries), registries);
                    h.assertTrue(again.contents(loose).equals(looseContents), "second round trip changed loose unit");
                    h.assertTrue(again.contents(mounted).equals(mountedExpected), "second round trip changed mounted unit");
                    h.assertTrue(again.undecodable(unknownUnit).equals(List.of(unknownEntry)), "unknown entry changed");

                    service(h).unmount(host(h, 1, 1, 1), mounted);
                })
                .thenWaitUntil(() -> h.assertTrue(registry.checkedOutBy(mounted).isEmpty(), "unit not returned"))
                .thenExecute(() -> h.assertTrue(registry.contents(mounted).equals(mountedExpected),
                        "returned contents differ: " + registry.contents(mounted)))
                .thenSucceed();
    }

    private static ItemEnchantments enchanted(GameTestHelper h) {
        ItemEnchantments.Mutable m = new ItemEnchantments.Mutable(ItemEnchantments.EMPTY);
        m.set(h.getLevel().registryAccess().lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.SHARPNESS), 3);
        return m.toImmutable();
    }

    // ---- host lifecycle ------------------------------------------------------------------------------

    @GameTest(template = "empty", batch = "storage")
    public static void networkKeepsItsStorageThroughRebuildsAndReturnsItWhenStopped(GameTestHelper h) {
        StorageRegistry registry = service(h).registry();
        UUID unit = UUID.randomUUID();
        Map<ItemKey, Long> contents = Map.of(key(Items.GOLD_INGOT), 10L);
        registry.setContents(unit, contents);
        h.setBlock(1, 1, 1, RackmountBlocks.CONTROLLER.get());
        h.setBlock(2, 1, 1, RackmountBlocks.cable(NodeColor.NONE));
        powerEachTick(h, new BlockPos(1, 1, 1));
        @SuppressWarnings("unchecked")
        NetworkHost<RackNetwork>[] first = new NetworkHost[1];
        @SuppressWarnings("unchecked")
        CompletableFuture<Long>[] stored = new CompletableFuture[1];
        h.startSequence()
                .thenWaitUntil(() -> online(h, 1, 1, 1))
                .thenExecute(() -> first[0] = host(h, 1, 1, 1))
                .thenExecute(() -> h.assertTrue(service(h).mount(first[0], unit, 1_000, 63, 5), "mount refused"))
                .thenExecute(() -> h.setBlock(3, 1, 1, RackmountBlocks.cable(NodeColor.NONE))) // rebuild
                .thenWaitUntil(() -> h.assertTrue(!manager(h).hasPendingRebuild(), "rebuild pending"))
                .thenExecute(() -> {
                    stored[0] = service(h).query(first[0], s -> s.items().stored(key(Items.GOLD_INGOT)));
                    h.assertTrue(host(h, 1, 1, 1) == first[0], "network was restarted by a rebuild");
                })
                .thenWaitUntil(() -> h.assertTrue(done(stored[0], "query") == 10L, "storage lost in rebuild"))
                .thenExecute(() -> h.destroyBlock(new BlockPos(1, 1, 1)))
                .thenWaitUntil(() -> {
                    h.assertTrue(first[0].isStopped(), "network still running without its controller");
                    h.assertTrue(registry.checkedOutBy(unit).isEmpty(), "unit not handed back");
                    h.assertTrue(registry.contents(unit).equals(contents), "contents changed: " + registry.contents(unit));
                })
                .thenSucceed();
    }

    @GameTest(template = "empty", batch = "storage")
    public static void oneStorageIdCannotBeMountedInTwoNetworks(GameTestHelper h) {
        UUID unit = UUID.randomUUID();
        h.setBlock(1, 1, 1, RackmountBlocks.CONTROLLER.get());
        h.setBlock(1, 1, 5, RackmountBlocks.CONTROLLER.get());
        h.startSequence()
                .thenWaitUntil(() -> {
                    host(h, 1, 1, 1);
                    host(h, 1, 1, 5);
                })
                .thenExecute(() -> {
                    h.assertTrue(service(h).mount(host(h, 1, 1, 1), unit, 100, 5, 5), "first mount refused");
                    h.assertTrue(!service(h).mount(host(h, 1, 1, 5), unit, 100, 5, 5), "second network mounted the same id");
                    service(h).unmount(host(h, 1, 1, 1), unit);
                })
                .thenWaitUntil(() -> h.assertTrue(service(h).registry().checkedOutBy(unit).isEmpty(), "not returned"))
                .thenExecute(() -> h.assertTrue(service(h).mount(host(h, 1, 1, 5), unit, 100, 5, 5),
                        "free id could not be mounted"))
                .thenSucceed();
    }
}
