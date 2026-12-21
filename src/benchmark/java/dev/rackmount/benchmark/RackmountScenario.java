package dev.rackmount.benchmark;

import dev.rackmount.compat.mekanism.MekanismRig;
import dev.rackmount.content.RackmountBlocks;
import dev.rackmount.content.RackmountItems;
import dev.rackmount.content.block.TerminalBlock;
import dev.rackmount.content.blockentity.ComputeRackBlockEntity;
import dev.rackmount.content.blockentity.MachineRackBlockEntity;
import dev.rackmount.content.blockentity.PatternRackBlockEntity;
import dev.rackmount.content.blockentity.StorageRackBlockEntity;
import dev.rackmount.content.item.EncodedPatternItem;
import dev.rackmount.content.item.MachineServerItem;
import dev.rackmount.core.crafting.CraftJob;
import dev.rackmount.core.crafting.CraftPlan;
import dev.rackmount.core.storage.StorageTransaction;
import dev.rackmount.crafting.EncodedPattern;
import dev.rackmount.gametest.MockPlayers;
import dev.rackmount.storage.ItemKey;
import dev.rackmount.world.CraftingJobs;
import dev.rackmount.world.NetworkKey;
import dev.rackmount.world.NetworkManager;
import dev.rackmount.world.RuntimeService;
import dev.rackmount.world.TerminalSession;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * Scenario B (DESIGN.md §16.3): the same 32 machines as Rackmount Machine Racks with Mekanism
 * Enrichment Chamber servers, one network: Controller (fed by the same Creative Energy Cube),
 * Switch Rack, Storage Rack with the ore, Pattern Rack (iron ore → 2 iron dust), Compute Rack and
 * a Terminal. One crafting job for {@code 2 × ore} dust keeps every rack busy: each is lent a batch
 * of 64 operations (§9), the items stay with the job.
 */
final class RackmountScenario implements Scenario {

    private static final int Y = 2;
    private static final BlockPos CUBE = new BlockPos(0, Y, 2);
    private static final BlockPos CONTROLLER = new BlockPos(1, Y, 2);
    private static final BlockPos SWITCH = new BlockPos(1, Y, 3);
    private static final BlockPos COMPUTE = new BlockPos(1, Y, 4);
    private static final BlockPos STORAGE = new BlockPos(1, Y + 1, 2);
    private static final BlockPos PATTERNS = new BlockPos(1, Y + 1, 3);
    private static final BlockPos TERMINAL = new BlockPos(1, Y + 1, 4);
    private static final ResourceLocation TYPE = ResourceLocation.fromNamespaceAndPath("rackmount", "mekanism_enrichment_chamber");
    private static final int MACHINES = 32;

    private final long ore;
    private int step;
    private CompletableFuture<Boolean> stored;
    private ServerPlayer player;
    private TerminalSession session;
    private long networkNanos;
    private int networkSamples;
    private long dropped = -1;
    private long ownNanos;

    RackmountScenario(long ore) {
        this.ore = ore;
    }

    @Override
    public String name() {
        return "Rackmount";
    }

    private static List<BlockPos> racks() {
        List<BlockPos> out = new ArrayList<>();
        for (int z = 2; z <= 3; z++) {
            for (int x = 2; x < 2 + MACHINES / 2; x++) {
                out.add(new BlockPos(x, Y, z));
            }
        }
        return out;
    }

    private static Item dust() {
        return BuiltInRegistries.ITEM.get(ResourceLocation.parse("mekanism:dust_iron"));
    }

    @Override
    public void build(GameTestHelper h) {
        h.setBlock(CONTROLLER, RackmountBlocks.CONTROLLER.get());
        h.setBlock(SWITCH, RackmountBlocks.SWITCH_RACK.get());
        h.setBlock(COMPUTE, RackmountBlocks.COMPUTE_RACK.get());
        h.setBlock(STORAGE, RackmountBlocks.STORAGE_RACK.get());
        h.setBlock(PATTERNS, RackmountBlocks.PATTERN_RACK.get());
        h.setBlock(TERMINAL, RackmountBlocks.TERMINAL.get());
        MekanismRig.creativeCube(h, CUBE, Direction.EAST);
        StorageRackBlockEntity storage = h.getBlockEntity(STORAGE);
        storage.slots().setItem(0, new ItemStack(RackmountItems.STORAGE_SERVERS.get(1).get())); // Item T2
        ComputeRackBlockEntity compute = h.getBlockEntity(COMPUTE);
        compute.slots().setItem(0, new ItemStack(RackmountItems.COMPUTE_MODULES.get(2).get())); // Memory T3
        compute.slots().setItem(ComputeRackBlockEntity.MEMORY_SLOTS, new ItemStack(RackmountItems.COMPUTE_MODULES.get(3).get()));
        PatternRackBlockEntity patterns = h.getBlockEntity(PATTERNS);
        patterns.slots().setItem(0, EncodedPatternItem.of(RackmountItems.ENCODED_PATTERN.get(), EncodedPattern.processing(TYPE,
                List.of(new ItemStack(Items.IRON_ORE)), List.of(new ItemStack(dust(), 2)), null)));
        for (BlockPos r : racks()) {
            h.setBlock(r, RackmountBlocks.MACHINE_RACK.get());
            MachineRackBlockEntity rack = h.getBlockEntity(r);
            rack.slots().setItem(MachineRackBlockEntity.SERVER, MachineServerItem.of(RackmountItems.MACHINE_SERVER.get(), TYPE));
        }
    }

    private NetworkManager manager(GameTestHelper h) {
        return NetworkManager.get(h.getLevel());
    }

    private NetworkKey key(GameTestHelper h) {
        return new NetworkKey(h.getLevel().dimension(), h.absolutePos(CONTROLLER));
    }

    @Override
    public String waiting(GameTestHelper h) {
        BlockPos controller = h.absolutePos(CONTROLLER);
        switch (step) {
            case 0 -> {
                if (!manager(h).power(controller).map(p -> p.online()).orElse(false)) {
                    return "network not online";
                }
                if (manager(h).machineCount(controller).orElse(0) != MACHINES) {
                    return "machine racks not known yet";
                }
                var host = manager(h).host(controller).orElseThrow();
                stored = RuntimeService.get(h.getLevel().getServer()).query(host, net -> net.accessibleItems().map(s -> {
                    StorageTransaction<ItemKey> tx = s.begin();
                    long in = tx.reserveInsertUpTo(ItemKey.of(new ItemStack(Items.IRON_ORE)), ore).commit();
                    tx.commit();
                    return in == ore;
                }).orElse(false));
                step = 1;
                return "storing the ore";
            }
            case 1 -> {
                if (!stored.isDone()) {
                    return "storing the ore";
                }
                if (!stored.join()) {
                    throw new GameTestAssertException("storage did not take " + ore + " ore");
                }
                player = terminalPlayer(h);
                session = TerminalBlock.open(player, h.getLevel(), h.absolutePos(TERMINAL))
                        .orElseThrow(() -> new GameTestAssertException("terminal did not open"));
                step = 2;
                return "opening the terminal";
            }
            case 2 -> {
                if (manager(h).keyAt(h.absolutePos(PATTERNS)).isEmpty()) {
                    return "pattern rack not in the network";
                }
                session.requestCraft(ItemKey.of(new ItemStack(dust())), (int) (2 * ore));
                step = 3;
                return "planning";
            }
            case 3 -> {
                if (session.craftPlan().isEmpty()) {
                    return "planning";
                }
                CraftPlan<ItemKey, EncodedPattern> plan = session.craftPlan().get();
                if (plan.status() != CraftPlan.Status.OK) {
                    throw new GameTestAssertException("plan is " + plan.status() + ", missing " + plan.missing());
                }
                session.startCraft(session.craftPlanId());
                step = 4;
                return "starting the job";
            }
            default -> {
                if (CraftingJobs.get(h.getLevel().getServer()).jobs(key(h)).isEmpty()) {
                    return "starting the job";
                }
                if (player != null) {
                    // A player standing there would tick too: it is not part of the setup.
                    player.closeContainer();
                    h.getLevel().getServer().getPlayerList().remove(player);
                    player = null;
                }
                return null;
            }
        }
    }

    @Override
    public long produced(GameTestHelper h) {
        long crafts = 0;
        for (CraftingJobs.Entry e : CraftingJobs.get(h.getLevel().getServer()).jobs(key(h))) {
            CraftJob<ItemKey, EncodedPattern> job = e.job();
            crafts += job.doneCrafts();
        }
        return 2 * crafts;
    }

    @Override
    public void sample(GameTestHelper h) {
        manager(h).host(h.absolutePos(CONTROLLER)).ifPresent(host -> {
            var stats = RuntimeService.get(h.getLevel().getServer()).stats(host);
            networkNanos += stats.meanNanos();
            networkSamples++;
            dropped = stats.ticksDropped();
            ownNanos += RuntimeService.get(h.getLevel().getServer()).mainThreadNanos()[1];
        });
    }

    @Override
    public String extra() {
        return networkSamples == 0 ? "" : String.format(java.util.Locale.ROOT,
                "network thread %.1f µs/tick, %d ticks dropped; Rackmount's own main-thread count %.1f µs/tick",
                networkNanos / (double) networkSamples / 1_000.0, dropped, ownNanos / (double) networkSamples / 1_000.0);
    }

    @Override
    public void clear(GameTestHelper h) {
        if (player != null) {
            h.getLevel().getServer().getPlayerList().remove(player);
        }
    }

    /** A mock player at the Terminal that may receive the Terminal's packets (as the crafting GameTests do). */
    @SuppressWarnings("removal")
    private static ServerPlayer terminalPlayer(GameTestHelper h) {
        ServerPlayer p = h.makeMockServerPlayerInLevel();
        BlockPos at = h.absolutePos(TERMINAL);
        p.moveTo(at.getX() + 0.5, at.getY() + 1, at.getZ() + 0.5);
        MockPlayers.allow(p, List.of(
                net.neoforged.neoforge.network.payload.AdvancedOpenScreenPayload.TYPE.id(),
                dev.rackmount.packet.TerminalContentsPayload.TYPE.id(),
                dev.rackmount.packet.CraftingPayloads.Craftables.TYPE.id(),
                dev.rackmount.packet.CraftingPayloads.Preview.TYPE.id(),
                dev.rackmount.packet.CraftingPayloads.Jobs.TYPE.id(),
                // The Creative Energy Cube next to it sends its state to players in range.
                ResourceLocation.fromNamespaceAndPath("mekanism", "update_tile"),
                // Jade (a dev runtime dependency) pings players a few ticks after they join.
                ResourceLocation.fromNamespaceAndPath("jade", "server_ping_v1")));
        return p;
    }
}
