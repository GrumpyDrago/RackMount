package dev.rackmount.gametest;

import dev.rackmount.Rackmount;
import dev.rackmount.config.RackmountConfig;
import dev.rackmount.content.RackmountBlocks;
import dev.rackmount.content.block.ControllerBlock;
import dev.rackmount.content.block.ControllerStatus;
import dev.rackmount.content.block.RackStatus;
import dev.rackmount.content.blockentity.SecurityRackBlockEntity;
import dev.rackmount.core.network.NodeColor;
import dev.rackmount.core.power.PowerSnapshot;
import dev.rackmount.security.CardHolder;
import dev.rackmount.world.NetworkManager;
import dev.rackmount.world.Placers;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.energy.IEnergyStorage;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * Phase 24 (DESIGN.md §6.2, §15): Energy Input Adapters take FE into their network's pool, like the
 * Controller, through the real capability as another mod would; at most their per-tick limit, only
 * while part of a running network with their ports, and even when the network has no power left.
 */
@GameTestHolder(Rackmount.MOD_ID)
@PrefixGameTestTemplate(false)
public final class EnergyAdapterGameTests {

    private static final BlockPos CONTROLLER = new BlockPos(1, 1, 1);
    private static final BlockPos ADAPTER = new BlockPos(3, 1, 1);

    private EnergyAdapterGameTests() {
    }

    private static NetworkManager manager(GameTestHelper h) {
        return NetworkManager.get(h.getLevel());
    }

    private static IEnergyStorage energy(GameTestHelper h, BlockPos pos) {
        IEnergyStorage e = h.getLevel().getCapability(Capabilities.EnergyStorage.BLOCK, h.absolutePos(pos), null);
        if (e == null) {
            throw new GameTestAssertException("no energy capability at " + pos);
        }
        return e;
    }

    private static boolean running(GameTestHelper h) {
        return manager(h).host(h.absolutePos(CONTROLLER)).isPresent();
    }

    private static PowerSnapshot<BlockPos> power(GameTestHelper h) {
        return manager(h).power(h.absolutePos(CONTROLLER)).orElseThrow(() -> new GameTestAssertException("network not running"));
    }

    /** Controller, a cable, then the adapter: the adapter is not next to the Controller. */
    private static void build(GameTestHelper h) {
        h.setBlock(CONTROLLER, RackmountBlocks.CONTROLLER.get());
        h.setBlock(new BlockPos(2, 1, 1), RackmountBlocks.cable(NodeColor.NONE));
        h.setBlock(ADAPTER, RackmountBlocks.ENERGY_INPUT_ADAPTER.get());
    }

    /**
     * A network fed only through an adapter (never through its Controller) comes online from nothing
     * and runs a Load Bank; the adapter shows ONLINE.
     */
    @GameTest(template = "empty", batch = "energy_adapter", timeoutTicks = 200)
    public static void adapterAloneRunsANetwork(GameTestHelper h) {
        build(h);
        BlockPos bank = new BlockPos(4, 1, 1);
        h.setBlock(bank, RackmountBlocks.LOAD_BANK_RACK.get());
        h.onEachTick(() -> {
            if (running(h)) {
                energy(h, ADAPTER).receiveEnergy(10_000, false);
            }
        });
        h.startSequence()
                .thenWaitUntil(() -> {
                    h.assertBlockProperty(CONTROLLER, ControllerBlock.STATUS, ControllerStatus.ONLINE);
                    h.assertBlockProperty(bank, RackStatus.PROPERTY, RackStatus.ONLINE);
                    h.assertBlockProperty(ADAPTER, RackStatus.PROPERTY, RackStatus.ONLINE);
                })
                .thenExecute(() -> {
                    IEnergyStorage e = energy(h, ADAPTER);
                    h.assertTrue(e.getMaxEnergyStored() == power(h).capacity(), "the adapter does not show the pool");
                    h.assertTrue(!e.canExtract() && e.extractEnergy(1_000, false) == 0, "energy came out of the adapter");
                })
                .thenSucceed();
    }

    /**
     * One adapter takes at most {@code energyInputAdapterMaxInput} per tick, all callers together, and
     * the full amount again the next tick; a simulated offer takes nothing.
     */
    @GameTest(template = "empty", batch = "energy_adapter", timeoutTicks = 200)
    public static void adapterTakesAtMostItsLimitPerTick(GameTestHelper h) {
        long before = RackmountConfig.ENERGY_INPUT_ADAPTER_MAX_INPUT.get();
        int limit = 1_000; // far below the pool's free space
        build(h);
        h.startSequence()
                .thenWaitUntil(() -> h.assertTrue(running(h), "network not running"))
                .thenExecute(() -> RackmountConfig.ENERGY_INPUT_ADAPTER_MAX_INPUT.set((long) limit))
                .thenExecute(() -> {
                    IEnergyStorage e = energy(h, ADAPTER);
                    h.assertTrue(e.receiveEnergy(5_000, true) == limit, "simulated offer");
                    int first = e.receiveEnergy(600, false);
                    int second = e.receiveEnergy(5_000, false);
                    int third = energy(h, ADAPTER).receiveEnergy(5_000, false); // a new capability instance
                    h.assertTrue(first == 600 && second == limit - 600 && third == 0,
                            "took " + first + " + " + second + " + " + third + " in one tick, limit " + limit);
                })
                .thenIdle(1)
                .thenExecute(() -> {
                    int next = energy(h, ADAPTER).receiveEnergy(5_000, false);
                    RackmountConfig.ENERGY_INPUT_ADAPTER_MAX_INPUT.set(before);
                    h.assertTrue(next == limit, "the next tick took " + next);
                })
                .thenWaitUntil(() -> h.assertTrue(power(h).stored() > 0, "nothing arrived in the pool"))
                .thenSucceed();
        h.onEachTick(() -> {
            if (h.getTick() > 150) {
                RackmountConfig.ENERGY_INPUT_ADAPTER_MAX_INPUT.set(before); // never leave the test value behind
            }
        });
    }

    /** No running network (alone, or with two Controllers: Conflict): the adapter takes nothing. */
    @GameTest(template = "empty", batch = "energy_adapter", timeoutTicks = 200)
    public static void adapterOutsideARunningNetworkTakesNothing(GameTestHelper h) {
        BlockPos alone = new BlockPos(1, 1, 4);
        h.setBlock(alone, RackmountBlocks.ENERGY_INPUT_ADAPTER.get());
        build(h);
        h.setBlock(new BlockPos(4, 1, 1), RackmountBlocks.CONTROLLER.get()); // a second Controller: Conflict
        h.startSequence()
                .thenIdle(10)
                .thenExecute(() -> {
                    h.assertTrue(energy(h, alone).receiveEnergy(1_000, false) == 0, "a lone adapter took energy");
                    h.assertTrue(energy(h, ADAPTER).receiveEnergy(1_000, false) == 0, "an adapter in Conflict took energy");
                    h.assertBlockProperty(ADAPTER, RackStatus.PROPERTY, RackStatus.OFFLINE);
                })
                .thenSucceed();
    }

    /** An adapter left without a port (DESIGN.md §5) takes nothing; the Controller still does. */
    @GameTest(template = "empty_large", batch = "energy_adapter", timeoutTicks = 300)
    public static void adapterWithoutAPortTakesNothing(GameTestHelper h) {
        int ports = RackmountConfig.CONTROLLER_BASE_PORTS.get();
        int perBank = RackmountConfig.LOAD_BANK_PORTS.get();
        if (perBank == 0 || ports / perBank > 18 || RackmountConfig.ENERGY_INPUT_ADAPTER_PORTS.get() == 0) {
            throw new GameTestAssertException("test needs the default port config");
        }
        h.setBlock(CONTROLLER, RackmountBlocks.CONTROLLER.get());
        BlockPos adapter = new BlockPos(2, 1, 1);
        h.setBlock(adapter, RackmountBlocks.ENERGY_INPUT_ADAPTER.get());
        for (int i = 0; i < ports / perBank; i++) {
            h.setBlock(new BlockPos(3 + i, 1, 1), RackmountBlocks.LOAD_BANK_RACK.get());
        }
        RuntimeGameTests.powerEachTick(h, CONTROLLER);
        h.startSequence()
                .thenWaitUntil(() -> h.assertTrue(running(h), "network not running"))
                .thenExecute(() -> ((dev.rackmount.content.blockentity.RackBlockEntity) h.getBlockEntity(adapter)).setPriority(0))
                .thenWaitUntil(() -> h.assertBlockProperty(adapter, RackStatus.PROPERTY, RackStatus.NO_PORT))
                .thenExecute(() -> h.assertTrue(energy(h, adapter).receiveEnergy(1_000, true) == 0,
                        "an adapter without a port took energy"))
                .thenSucceed();
    }

    /** An adapter placed by a player without BUILD on a secured network stays out and takes nothing. */
    @GameTest(template = "empty", batch = "energy_adapter", timeoutTicks = 300)
    public static void unauthorizedAdapterTakesNothing(GameTestHelper h) {
        UUID owner = UUID.fromString("00000000-0000-4000-8000-0000000000c1");
        UUID stranger = UUID.fromString("00000000-0000-4000-8000-0000000000c2");
        h.setBlock(CONTROLLER, RackmountBlocks.CONTROLLER.get());
        h.setBlock(new BlockPos(1, 1, 2), RackmountBlocks.SECURITY_RACK.get());
        ((SecurityRackBlockEntity) h.getBlockEntity(new BlockPos(1, 1, 2))).setOwner(new CardHolder(owner, "owner"));
        RuntimeGameTests.powerEachTick(h, CONTROLLER);
        h.startSequence()
                .thenWaitUntil(() -> h.assertTrue(manager(h).policyAt(h.absolutePos(CONTROLLER)).secured(), "not secured yet"))
                .thenExecute(() -> {
                    Placers.get(h.getLevel()).set(h.absolutePos(new BlockPos(2, 1, 1)), stranger);
                    h.setBlock(new BlockPos(2, 1, 1), RackmountBlocks.ENERGY_INPUT_ADAPTER.get());
                })
                .thenWaitUntil(() -> SecurityGameTests.disconnected(h, new BlockPos(2, 1, 1)))
                .thenExecute(() -> h.assertTrue(energy(h, new BlockPos(2, 1, 1)).receiveEnergy(1_000, false) == 0,
                        "an unauthorized adapter took energy"))
                .thenSucceed();
    }

    private static net.minecraft.nbt.CompoundTag info(GameTestHelper h, BlockPos pos) {
        net.minecraft.nbt.CompoundTag tag = new net.minecraft.nbt.CompoundTag();
        dev.rackmount.world.BlockInfo.write(h.getLevel(), h.absolutePos(pos), h.getLevel().getBlockEntity(h.absolutePos(pos)), tag);
        return tag;
    }

    /**
     * The power warning (DESIGN.md §6.5) as Jade shows it on the Controller and on an adapter: a
     * network fed less than its Load Bank wants is short of power; fed enough, there is no warning and
     * the input rate shows what comes in.
     */
    @GameTest(template = "empty", batch = "energy_adapter", timeoutTicks = 400)
    public static void underfedNetworkWarns(GameTestHelper h) {
        build(h);
        BlockPos bank = new BlockPos(4, 1, 1);
        h.setBlock(bank, RackmountBlocks.LOAD_BANK_RACK.get());
        long infra = RackmountConfig.CONTROLLER_IDLE.get();
        long want = infra + RackmountConfig.LOAD_BANK_DRAW.get() + RackmountConfig.ENERGY_INPUT_ADAPTER_IDLE.get();
        long[] feed = {infra}; // the infrastructure only: the Load Bank stays off
        h.onEachTick(() -> {
            if (running(h)) {
                energy(h, ADAPTER).receiveEnergy((int) feed[0], false);
            }
        });
        h.startSequence()
                .thenWaitUntil(() -> h.assertTrue(running(h), "network not running"))
                .thenWaitUntil(() -> {
                    var tag = info(h, CONTROLLER);
                    h.assertTrue("SHORTAGE".equals(tag.getString("warn")), "no shortage warning: " + tag);
                    h.assertTrue(tag.getLong("warn_demand") == want, "demand " + tag.getLong("warn_demand") + ", expected " + want);
                    h.assertTrue("SHORTAGE".equals(info(h, ADAPTER).getString("warn")), "the adapter does not warn");
                })
                .thenExecute(() -> feed[0] = want * 2)
                .thenWaitUntil(() -> {
                    var tag = info(h, CONTROLLER);
                    h.assertFalse(tag.contains("warn"), "still warns: " + tag);
                    h.assertTrue(tag.getLong("input_rate") >= want, "input rate " + tag.getLong("input_rate"));
                    h.assertBlockProperty(bank, RackStatus.PROPERTY, RackStatus.ONLINE);
                })
                .thenSucceed();
    }
}
