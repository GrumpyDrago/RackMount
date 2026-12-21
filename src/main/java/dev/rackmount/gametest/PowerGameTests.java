package dev.rackmount.gametest;

import dev.rackmount.Rackmount;
import dev.rackmount.config.RackmountConfig;
import dev.rackmount.content.RackmountBlocks;
import dev.rackmount.content.RackmountItems;
import dev.rackmount.content.block.ControllerBlock;
import dev.rackmount.content.block.ControllerStatus;
import dev.rackmount.content.block.RackStatus;
import dev.rackmount.content.blockentity.LoadBankRackBlockEntity;
import dev.rackmount.core.power.PowerSnapshot;
import dev.rackmount.core.runtime.NetworkHost;
import dev.rackmount.storage.ItemKey;
import dev.rackmount.world.NetworkKey;
import dev.rackmount.world.NetworkManager;
import dev.rackmount.world.RackNetwork;
import dev.rackmount.world.RuntimeService;
import dev.rackmount.world.StorageRegistry;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.energy.IEnergyStorage;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * Phase 4 acceptance tests (DESIGN.md §15): shortage disables racks by priority, critical racks
 * stay up, no item loss on power loss. Also the energy input, UPS capacity, ports and persistence.
 * Energy is supplied through the Controller's real capability, as another mod would.
 */
@GameTestHolder(Rackmount.MOD_ID)
@PrefixGameTestTemplate(false)
public final class PowerGameTests {

    private static final BlockPos CONTROLLER = new BlockPos(1, 1, 1);

    private PowerGameTests() {
    }

    // ---- helpers ---------------------------------------------------------------------------------

    private static NetworkManager manager(GameTestHelper h) {
        return NetworkManager.get(h.getLevel());
    }

    private static RuntimeService service(GameTestHelper h) {
        return RuntimeService.get(h.getLevel().getServer());
    }

    private static IEnergyStorage energy(GameTestHelper h, BlockPos pos) {
        IEnergyStorage e = h.getLevel().getCapability(Capabilities.EnergyStorage.BLOCK, h.absolutePos(pos), null);
        if (e == null) {
            throw new GameTestAssertException("no energy capability at " + pos);
        }
        return e;
    }

    private static PowerSnapshot<BlockPos> power(GameTestHelper h) {
        return manager(h).power(h.absolutePos(CONTROLLER))
                .orElseThrow(() -> new GameTestAssertException("network not running"));
    }

    private static NetworkHost<RackNetwork> host(GameTestHelper h) {
        return manager(h).host(h.absolutePos(CONTROLLER))
                .orElseThrow(() -> new GameTestAssertException("network not running"));
    }

    private static boolean running(GameTestHelper h) {
        return manager(h).host(h.absolutePos(CONTROLLER)).isPresent();
    }

    /** Feeds {@code feed[0]} FE into the Controller every tick (if it accepts). */
    private static void feedEachTick(GameTestHelper h, long[] feed) {
        h.onEachTick(() -> {
            if (feed[0] > 0 && running(h)) {
                energy(h, CONTROLLER).receiveEnergy((int) feed[0], false);
            }
        });
    }

    private static LoadBankRackBlockEntity bank(GameTestHelper h, BlockPos pos) {
        return h.getBlockEntity(pos);
    }

    private static void assertRack(GameTestHelper h, BlockPos pos, RackStatus expected) {
        h.assertBlockProperty(pos, RackStatus.PROPERTY, expected);
    }

    private static void assertController(GameTestHelper h, ControllerStatus expected) {
        h.assertBlockProperty(CONTROLLER, ControllerBlock.STATUS, expected);
    }

    private static <T> T done(CompletableFuture<T> f, String what) {
        if (f == null) {
            throw new GameTestAssertException(what + " was never requested (an earlier step failed)");
        }
        if (!f.isDone()) {
            throw new GameTestAssertException("waiting for " + what);
        }
        return f.join();
    }

    private static long draw() {
        return RackmountConfig.LOAD_BANK_DRAW.get();
    }

    private static long infrastructure() {
        return RackmountConfig.CONTROLLER_IDLE.get();
    }

    // ---- energy input ------------------------------------------------------------------------------

    @GameTest(template = "empty", batch = "power")
    public static void controllerAcceptsEnergyUpToItsCapacity(GameTestHelper h) {
        h.setBlock(CONTROLLER, RackmountBlocks.CONTROLLER.get());
        long capacity = RackmountConfig.CONTROLLER_BUFFER.get();
        h.startSequence()
                .thenWaitUntil(() -> host(h))
                .thenExecute(() -> {
                    IEnergyStorage e = energy(h, CONTROLLER);
                    h.assertFalse(e.canExtract(), "the Controller must not give energy out");
                    h.assertTrue(e.extractEnergy(100, false) == 0, "extracted energy");
                    int simulated = e.receiveEnergy(Integer.MAX_VALUE, true);
                    h.assertTrue(simulated == capacity, "simulated " + simulated + ", capacity " + capacity);
                    int accepted = e.receiveEnergy(Integer.MAX_VALUE, false);
                    h.assertTrue(accepted == capacity, "accepted " + accepted + ", capacity " + capacity);
                    h.assertTrue(e.receiveEnergy(1_000, false) == 0, "accepted more than fits before it arrived");
                })
                .thenWaitUntil(() -> {
                    PowerSnapshot<BlockPos> p = power(h);
                    h.assertTrue(p.online(), "not online with a full pool");
                    h.assertTrue(p.stored() <= capacity && p.stored() > capacity - 200, "stored " + p.stored());
                    h.assertTrue(p.wasted() == 0, "energy was lost: " + p.wasted());
                    assertController(h, ControllerStatus.ONLINE);
                })
                .thenSucceed();
    }

    // ---- acceptance: shortage by priority, critical stays up ----------------------------------------

    @GameTest(template = "empty", batch = "power", timeoutTicks = 400)
    public static void shortageShutsRacksDownByPriorityAndCriticalStaysUp(GameTestHelper h) {
        BlockPos low = new BlockPos(2, 1, 1);
        BlockPos high = new BlockPos(3, 1, 1);
        BlockPos critical = new BlockPos(4, 1, 1);
        h.setBlock(CONTROLLER, RackmountBlocks.CONTROLLER.get());
        for (BlockPos pos : new BlockPos[] {low, high, critical}) {
            h.setBlock(pos, RackmountBlocks.LOAD_BANK_RACK.get());
        }
        long[] feed = {0};
        feedEachTick(h, feed);
        h.startSequence()
                .thenWaitUntil(() -> host(h))
                .thenExecute(() -> {
                    bank(h, low).setPriority(1);
                    bank(h, high).setPriority(8);
                    bank(h, critical).setPriority(0);
                    bank(h, critical).setCritical(true);
                    feed[0] = infrastructure() + 3 * draw(); // exactly enough for everything
                })
                .thenWaitUntil(() -> {
                    assertController(h, ControllerStatus.ONLINE);
                    assertRack(h, low, RackStatus.ONLINE);
                    assertRack(h, high, RackStatus.ONLINE);
                    assertRack(h, critical, RackStatus.ONLINE);
                })
                .thenExecute(() -> feed[0] = infrastructure() + 2 * draw())
                .thenWaitUntil(() -> {
                    assertRack(h, low, RackStatus.NO_POWER); // lowest priority goes first
                    assertRack(h, high, RackStatus.ONLINE);
                    assertRack(h, critical, RackStatus.ONLINE);
                })
                .thenExecute(() -> feed[0] = infrastructure() + draw())
                .thenWaitUntil(() -> {
                    assertRack(h, low, RackStatus.NO_POWER);
                    assertRack(h, high, RackStatus.NO_POWER); // priority 8, but not critical
                    assertRack(h, critical, RackStatus.ONLINE); // priority 0, critical: stays up
                })
                .thenExecute(() -> feed[0] = infrastructure())
                .thenWaitUntil(() -> {
                    assertRack(h, critical, RackStatus.NO_POWER);
                    assertController(h, ControllerStatus.ONLINE); // infrastructure still paid
                })
                .thenExecute(() -> feed[0] = 0)
                .thenWaitUntil(() -> {
                    assertController(h, ControllerStatus.NO_POWER);
                    h.assertFalse(power(h).online(), "still online without energy");
                })
                .thenSucceed();
    }

    // ---- acceptance: no item loss on power loss -----------------------------------------------------

    @GameTest(template = "empty", batch = "power", timeoutTicks = 300)
    public static void losingPowerNeverLosesItems(GameTestHelper h) {
        UUID unit = UUID.randomUUID();
        ItemKey stone = new ItemKey(Items.STONE, DataComponentPatch.EMPTY);
        ItemKey diamonds = new ItemKey(Items.DIAMOND, DataComponentPatch.EMPTY);
        Map<ItemKey, Long> contents = Map.of(stone, 5_000L, diamonds, 64L);
        StorageRegistry registry = service(h).registry();
        registry.setContents(unit, contents);
        h.setBlock(CONTROLLER, RackmountBlocks.CONTROLLER.get());
        long[] feed = {0};
        feedEachTick(h, feed);
        @SuppressWarnings("unchecked")
        CompletableFuture<String>[] check = new CompletableFuture[1];
        h.startSequence()
                .thenWaitUntil(() -> host(h))
                .thenExecute(() -> {
                    h.assertTrue(service(h).mount(host(h), unit, 1_000_000, 63, 5), "mount refused");
                    feed[0] = infrastructure(); // exactly the Controller's draw: the pool stays empty
                })
                .thenWaitUntil(() -> assertController(h, ControllerStatus.ONLINE))
                .thenExecute(() -> check[0] = service(h).query(host(h), s -> s.accessibleItems()
                        .map(items -> items.stored(stone) == 5_000 && items.stored(diamonds) == 64 ? "ok" : "wrong counts")
                        .orElse("inaccessible while powered")))
                .thenWaitUntil(() -> h.assertTrue(done(check[0], "powered check").equals("ok"), done(check[0], "")))
                .thenExecute(() -> feed[0] = 0) // power cut
                .thenWaitUntil(() -> assertController(h, ControllerStatus.NO_POWER))
                .thenExecute(() -> check[0] = service(h).query(host(h), s -> {
                    if (s.accessibleItems().isPresent()) {
                        return "storage still accessible without power";
                    }
                    // Unpowered units are disabled (invisible), so look at the units themselves.
                    long stoneLeft = s.items().units().stream().mapToLong(u -> u.stored(stone)).sum();
                    long diamondsLeft = s.items().units().stream().mapToLong(u -> u.stored(diamonds)).sum();
                    if (stoneLeft != 5_000 || diamondsLeft != 64) {
                        return "items changed: " + stoneLeft + " stone, " + diamondsLeft + " diamonds";
                    }
                    return "ok";
                }))
                .thenWaitUntil(() -> h.assertTrue(done(check[0], "unpowered check").equals("ok"), done(check[0], "")))
                .thenExecute(() -> {
                    // Saving without power keeps everything.
                    CompoundTag saved = registry.save(new CompoundTag(), h.getLevel().registryAccess());
                    StorageRegistry reloaded = StorageRegistry.load(saved, h.getLevel().registryAccess());
                    h.assertTrue(reloaded.contents(unit).equals(contents), "saved without power: " + reloaded.contents(unit));
                    feed[0] = infrastructure(); // power back
                })
                .thenWaitUntil(() -> assertController(h, ControllerStatus.ONLINE))
                .thenExecute(() -> check[0] = service(h).query(host(h), s -> s.accessibleItems()
                        .map(items -> items.stored(stone) == 5_000 && items.stored(diamonds) == 64 ? "ok" : "wrong counts")
                        .orElse("inaccessible after power returned")))
                .thenWaitUntil(() -> h.assertTrue(done(check[0], "restored check").equals("ok"), done(check[0], "")))
                .thenExecute(() -> service(h).unmount(host(h), unit))
                .thenWaitUntil(() -> {
                    h.assertTrue(registry.checkedOutBy(unit).isEmpty(), "not returned");
                    h.assertTrue(registry.contents(unit).equals(contents), "contents changed: " + registry.contents(unit));
                })
                .thenSucceed();
    }

    // ---- UPS Rack ------------------------------------------------------------------------------------

    @GameTest(template = "empty", batch = "power")
    public static void batteryModulesAddCapacityAndRemovingOneLosesWhatNoLongerFits(GameTestHelper h) {
        BlockPos ups = new BlockPos(2, 1, 1);
        h.setBlock(CONTROLLER, RackmountBlocks.CONTROLLER.get());
        h.setBlock(ups, RackmountBlocks.UPS_RACK.get());
        long base = RackmountConfig.CONTROLLER_BUFFER.get();
        long module = RackmountConfig.batteryCapacity(1);
        Player player = h.makeMockPlayer(GameType.SURVIVAL);
        h.startSequence()
                .thenWaitUntil(() -> h.assertTrue(power(h).capacity() == base, "capacity " + power(h).capacity()))
                .thenExecute(() -> {
                    player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(RackmountItems.BATTERY_MODULE_T1.get(), 2));
                    h.useBlock(ups, player);
                    h.assertTrue(player.getMainHandItem().getCount() == 1, "module not taken from the hand");
                })
                .thenWaitUntil(() -> h.assertTrue(power(h).capacity() == base + module, "capacity " + power(h).capacity()))
                .thenExecute(() -> {
                    int accepted = energy(h, CONTROLLER).receiveEnergy(Integer.MAX_VALUE, false);
                    h.assertTrue(accepted == base + module, "accepted " + accepted);
                })
                .thenWaitUntil(() -> h.assertTrue(power(h).stored() > base + module - 1_000, "stored " + power(h).stored()))
                .thenExecute(() -> {
                    player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
                    player.setShiftKeyDown(true);
                    h.useBlock(ups, player); // take the module out
                    h.assertTrue(player.getInventory().countItem(RackmountItems.BATTERY_MODULE_T1.get()) == 1,
                            "module not given back");
                })
                .thenWaitUntil(() -> {
                    PowerSnapshot<BlockPos> p = power(h);
                    h.assertTrue(p.capacity() == base, "capacity " + p.capacity());
                    h.assertTrue(p.stored() <= base && p.stored() > base - 1_000, "stored " + p.stored());
                    h.assertTrue(p.wasted() > module - 1_000, "the energy over capacity should be gone: " + p.wasted());
                })
                .thenSucceed();
    }

    // ---- ports ---------------------------------------------------------------------------------------

    @GameTest(template = "empty_large", batch = "power", timeoutTicks = 300)
    public static void racksBeyondThePortCapacityShowNoPortAndDrawNothing(GameTestHelper h) {
        int ports = RackmountConfig.CONTROLLER_BASE_PORTS.get();
        int perBank = RackmountConfig.LOAD_BANK_PORTS.get();
        int fit = perBank == 0 ? 18 : Math.min(18, ports / perBank);
        int banks = fit + 1;
        if (banks > 19) {
            throw new GameTestAssertException("test needs a narrower port config");
        }
        h.setBlock(CONTROLLER, RackmountBlocks.CONTROLLER.get());
        for (int i = 0; i < banks; i++) {
            h.setBlock(new BlockPos(2 + i, 1, 1), RackmountBlocks.LOAD_BANK_RACK.get());
        }
        BlockPos leastImportant = new BlockPos(2 + banks / 2, 1, 1);
        long[] feed = {0};
        feedEachTick(h, feed);
        h.startSequence()
                .thenWaitUntil(() -> host(h))
                .thenExecute(() -> {
                    bank(h, leastImportant).setPriority(0);
                    // Enough for every rack: a rack without a port must still draw nothing.
                    feed[0] = infrastructure() + (long) banks * draw();
                })
                .thenWaitUntil(() -> {
                    assertRack(h, leastImportant, RackStatus.NO_PORT);
                    for (int i = 0; i < banks; i++) {
                        BlockPos pos = new BlockPos(2 + i, 1, 1);
                        if (!pos.equals(leastImportant)) {
                            assertRack(h, pos, RackStatus.ONLINE);
                        }
                    }
                    long expected = infrastructure() + (long) fit * draw();
                    h.assertTrue(power(h).draw() == expected, "draw " + power(h).draw() + ", expected " + expected);
                })
                .thenSucceed();
    }

    // ---- persistence ---------------------------------------------------------------------------------

    @GameTest(template = "empty", batch = "power", timeoutTicks = 300)
    public static void energyIsSavedKeptThroughConflictAndLostWhenTheControllerBreaks(GameTestHelper h) {
        h.setBlock(CONTROLLER, RackmountBlocks.CONTROLLER.get());
        BlockPos second = new BlockPos(2, 1, 1);
        NetworkKey key = new NetworkKey(h.getLevel().dimension(), h.absolutePos(CONTROLLER));
        StorageRegistry registry = service(h).registry();
        h.startSequence()
                .thenWaitUntil(() -> host(h))
                .thenExecute(() -> energy(h, CONTROLLER).receiveEnergy(50_000, false))
                .thenWaitUntil(() -> h.assertTrue(power(h).stored() > 49_000, "stored " + power(h).stored()))
                .thenExecute(() -> {
                    CompoundTag saved = registry.save(new CompoundTag(), h.getLevel().registryAccess());
                    long reloaded = StorageRegistry.load(saved, h.getLevel().registryAccess()).networkEnergy(key);
                    h.assertTrue(reloaded > 49_000 && reloaded <= 50_000, "saved energy " + reloaded);
                    h.setBlock(second, RackmountBlocks.CONTROLLER.get()); // conflict: the network stops
                })
                .thenWaitUntil(() -> {
                    h.assertFalse(running(h), "still running in conflict");
                    h.assertTrue(registry.networkEnergy(key) > 49_000, "energy lost in conflict: " + registry.networkEnergy(key));
                })
                .thenExecute(() -> h.setBlock(second, Blocks.AIR))
                .thenWaitUntil(() -> h.assertTrue(power(h).stored() > 49_000, "energy not restored: " + power(h).stored()))
                .thenExecute(() -> h.destroyBlock(CONTROLLER))
                .thenWaitUntil(() -> {
                    h.assertFalse(running(h), "running without a controller");
                    h.assertTrue(registry.networkEnergy(key) == 0, "energy kept after the controller broke");
                })
                .thenExecute(() -> h.setBlock(CONTROLLER, RackmountBlocks.CONTROLLER.get()))
                .thenWaitUntil(() -> h.assertTrue(power(h).stored() == 0, "a new controller inherited " + power(h).stored()))
                .thenSucceed();
    }

    // ---- Network Tool --------------------------------------------------------------------------------

    @GameTest(template = "empty", batch = "power")
    public static void networkToolSetsPriorityAndCritical(GameTestHelper h) {
        BlockPos rack = new BlockPos(2, 1, 1);
        h.setBlock(CONTROLLER, RackmountBlocks.CONTROLLER.get());
        h.setBlock(rack, RackmountBlocks.LOAD_BANK_RACK.get());
        Player player = h.makeMockPlayer(GameType.SURVIVAL);
        ItemStack tool = new ItemStack(RackmountItems.NETWORK_TOOL.get());
        player.setItemInHand(InteractionHand.MAIN_HAND, tool);
        BlockPos abs = h.absolutePos(rack);
        UseOnContext use = new UseOnContext(player, InteractionHand.MAIN_HAND,
                new BlockHitResult(Vec3.atCenterOf(abs), Direction.UP, abs, false));
        h.startSequence()
                .thenWaitUntil(() -> host(h))
                .thenExecute(() -> {
                    LoadBankRackBlockEntity be = bank(h, rack);
                    h.assertTrue(be.priority() == 5 && !be.critical(), "unexpected defaults");
                    tool.onItemUseFirst(use);
                    h.assertTrue(be.priority() == 6, "priority " + be.priority());
                    be.setPriority(9);
                    tool.onItemUseFirst(use);
                    h.assertTrue(be.priority() == 0, "priority should wrap to 0: " + be.priority());
                    player.setShiftKeyDown(true);
                    tool.onItemUseFirst(use);
                    h.assertTrue(be.critical(), "critical not toggled");
                    h.assertTrue(be.priority() == 0, "sneaking changed the priority");
                })
                .thenSucceed();
    }

    // ---- config reload -------------------------------------------------------------------------------

    /**
     * A running network takes a changed config without a rebuild (found in game: it kept the old
     * draws until a rack changed). Its own batch: the changed value is global while the test runs.
     */
    @GameTest(template = "empty", batch = "config", timeoutTicks = 200)
    public static void configReloadReachesRunningNetworks(GameTestHelper h) {
        long before = draw();
        long after = Math.max(1, before / 2);
        h.setBlock(CONTROLLER, RackmountBlocks.CONTROLLER.get());
        h.setBlock(new BlockPos(2, 1, 1), RackmountBlocks.LOAD_BANK_RACK.get());
        long[] feed = {0};
        feedEachTick(h, feed);
        h.startSequence()
                .thenWaitUntil(() -> host(h))
                .thenExecute(() -> feed[0] = infrastructure() + before)
                .thenWaitUntil(() -> h.assertTrue(power(h).draw() == infrastructure() + before,
                        "draw " + power(h).draw() + " before the reload"))
                .thenExecute(() -> {
                    RackmountConfig.LOAD_BANK_DRAW.set(after);
                    RackmountConfig.markReloaded(); // what ModConfigEvent.Reloading does
                })
                .thenWaitUntil(() -> h.assertTrue(power(h).draw() == infrastructure() + after,
                        "draw " + power(h).draw() + " after the reload, expected " + (infrastructure() + after)))
                .thenExecute(() -> {
                    RackmountConfig.LOAD_BANK_DRAW.set(before);
                    RackmountConfig.markReloaded();
                })
                .thenWaitUntil(() -> h.assertTrue(power(h).draw() == infrastructure() + before, "draw not restored"))
                .thenSucceed();
    }
}
