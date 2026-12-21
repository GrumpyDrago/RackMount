package dev.rackmount.gametest;

import dev.rackmount.Rackmount;
import dev.rackmount.content.RackmountBlocks;
import dev.rackmount.content.RackmountItems;
import dev.rackmount.content.blockentity.MachineRackBlockEntity;
import dev.rackmount.content.blockentity.SecurityRackBlockEntity;
import dev.rackmount.content.blockentity.ServerSlotState;
import dev.rackmount.content.blockentity.StorageRackBlockEntity;
import dev.rackmount.content.item.AccessCardItem;
import dev.rackmount.content.item.MachineServerItem;
import dev.rackmount.core.security.Permission;
import dev.rackmount.security.CardHolder;
import dev.rackmount.storage.ItemKey;
import dev.rackmount.world.ComputerAccess;
import dev.rackmount.world.NetworkAdmin;
import dev.rackmount.world.NetworkManager;
import dev.rackmount.world.Placers;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * Phase 15 acceptance tests of what computers may do (DESIGN.md §12), through {@link ComputerAccess}
 * so they run with or without CC: Tweaked: crafts requested and cancelled, Machine Rack settings,
 * and the permissions of the placer the computer acts as (§10).
 */
@GameTestHolder(Rackmount.MOD_ID)
@PrefixGameTestTemplate(false)
public final class ComputerAccessGameTests {

    private ComputerAccessGameTests() {
    }

    private static <T> T refused(GameTestHelper h, java.util.function.Supplier<T> call, String expected) {
        try {
            call.get();
        } catch (ComputerAccess.Refused e) {
            h.assertTrue(e.getMessage().equals(expected), "refused with \"" + e.getMessage() + "\", expected \"" + expected + "\"");
            return null;
        }
        throw new net.minecraft.gametest.framework.GameTestAssertException("not refused, expected \"" + expected + "\"");
    }

    // ---- autocrafting ------------------------------------------------------------------------------

    @GameTest(template = "empty", batch = "computer15", timeoutTicks = 1200)
    public static void computerCraftsCancelsAndReportsMissing(GameTestHelper h) {
        CraftingGameTests.build(h, true);
        CraftingGameTests.addPatterns(h, CraftingGameTests.planks(), CraftingGameTests.piston(), CraftingGameTests.ironIngot());
        BlockPos terminal = h.absolutePos(CraftingGameTests.TERMINAL);
        Map<Item, Long> items = Map.of(Items.OAK_LOG, 1L, Items.COBBLESTONE, 4L, Items.RAW_IRON, 1L, Items.REDSTONE, 1L);
        ComputerAccess.CraftResult[] r = new ComputerAccess.CraftResult[2];
        StorageGameTests.Probe<Map<ItemKey, Long>> probe = new StorageGameTests.Probe<>();
        h.startSequence()
                .thenWaitUntil(() -> CraftingGameTests.ready(h))
                .thenExecute(() -> CraftingGameTests.store(h, items))
                .thenWaitUntil(() -> CraftingGameTests.expectStored(h, probe, items))
                .thenExecute(() -> {
                    h.assertTrue(ComputerAccess.craftables(h.getLevel(), terminal).stream().anyMatch(k -> k.item() == Items.PISTON),
                            "piston not craftable: " + ComputerAccess.craftables(h.getLevel(), terminal));
                    ComputerAccess.craft(h.getLevel(), terminal, Items.PISTON, 1, "Computer #1", res -> r[0] = res);
                })
                .thenWaitUntil(() -> h.assertTrue(r[0] != null, "no answer yet"))
                .thenExecute(() -> {
                    h.assertTrue(r[0].jobId() > 0, "craft not started: " + r[0]);
                    List<NetworkAdmin.Job> jobs = ComputerAccess.jobs(h.getLevel(), terminal);
                    h.assertTrue(jobs.size() == 1 && jobs.get(0).id() == r[0].jobId() && jobs.get(0).requester().equals("Computer #1")
                            && jobs.get(0).target().item() == Items.PISTON, "jobs: " + jobs);
                    h.assertTrue(ComputerAccess.cancel(h.getLevel(), terminal, r[0].jobId()), "cancel refused");
                    h.assertFalse(ComputerAccess.cancel(h.getLevel(), terminal, r[0].jobId() + 1000), "cancelled a job that is not there");
                })
                .thenWaitUntil(() -> CraftingGameTests.noJobs(h))
                .thenWaitUntil(() -> CraftingGameTests.expectStored(h, probe, items)) // everything came back
                // Five pistons need more than is there: nothing starts, and it says what is missing.
                .thenExecute(() -> ComputerAccess.craft(h.getLevel(), terminal, Items.PISTON, 5, "Computer #1", res -> r[1] = res))
                .thenWaitUntil(() -> h.assertTrue(r[1] != null, "no answer yet"))
                .thenExecute(() -> {
                    h.assertTrue(r[1].jobId() == 0 && "missing".equals(r[1].error()) && !r[1].missing().isEmpty(), "result " + r[1]);
                    h.assertTrue(ComputerAccess.jobs(h.getLevel(), terminal).isEmpty(), "a job started");
                    refused(h, () -> {
                        ComputerAccess.craft(h.getLevel(), terminal, Items.PISTON, 0, "Computer #1", res -> { });
                        return null;
                    }, "amount must be at least 1");
                })
                .thenWaitUntil(() -> CraftingGameTests.expectStored(h, probe, items))
                .thenSucceed();
    }

    @GameTest(template = "empty", batch = "computer15", timeoutTicks = 1200)
    public static void computerCraftCompletes(GameTestHelper h) {
        CraftingGameTests.build(h, true);
        CraftingGameTests.addPatterns(h, CraftingGameTests.planks());
        BlockPos terminal = h.absolutePos(CraftingGameTests.TERMINAL);
        ComputerAccess.CraftResult[] r = new ComputerAccess.CraftResult[1];
        StorageGameTests.Probe<Map<ItemKey, Long>> probe = new StorageGameTests.Probe<>();
        h.startSequence()
                .thenWaitUntil(() -> CraftingGameTests.ready(h))
                .thenExecute(() -> CraftingGameTests.store(h, Map.of(Items.OAK_LOG, 2L)))
                .thenWaitUntil(() -> CraftingGameTests.expectStored(h, probe, Map.of(Items.OAK_LOG, 2L)))
                .thenExecute(() -> ComputerAccess.craft(h.getLevel(), terminal, Items.OAK_PLANKS, 8, "Computer #7", res -> r[0] = res))
                .thenWaitUntil(() -> h.assertTrue(r[0] != null, "no answer yet"))
                .thenExecute(() -> h.assertTrue(r[0].jobId() > 0, "craft not started: " + r[0]))
                .thenWaitUntil(() -> CraftingGameTests.expectStored(h, probe, Map.of(Items.OAK_PLANKS, 8L)))
                .thenWaitUntil(() -> CraftingGameTests.noJobs(h))
                .thenSucceed();
    }

    // ---- Machine Racks -------------------------------------------------------------------------------

    @GameTest(template = "empty", batch = "computer15", timeoutTicks = 400)
    public static void computerReadsAndSetsMachineRacks(GameTestHelper h) {
        CraftingGameTests.build(h, false);
        BlockPos furnace = h.absolutePos(CraftingGameTests.FURNACE);
        MachineRackBlockEntity rack = CraftingGameTests.machine(h, CraftingGameTests.FURNACE);
        h.startSequence()
                .thenWaitUntil(() -> CraftingGameTests.ready(h))
                .thenExecute(() -> {
                    ComputerAccess.Machine m = ComputerAccess.machine(h.getLevel(), furnace);
                    h.assertTrue(m.type().equals(java.util.Optional.of(ResourceLocation.fromNamespaceAndPath(Rackmount.MOD_ID, "furnace"))),
                            "type " + m.type());
                    h.assertTrue(m.status().equals(rack.status().name().toLowerCase(java.util.Locale.ROOT)), "status " + m.status());
                    boolean before = rack.autoSleep();
                    ComputerAccess.setAutoSleep(h.getLevel(), furnace, !before);
                    h.assertTrue(rack.autoSleep() == !before, "auto sleep not changed");
                    h.assertTrue(ComputerAccess.machine(h.getLevel(), furnace).autoSleep() == !before, "auto sleep not read back");
                    refused(h, () -> {
                        ComputerAccess.setSelected(h.getLevel(), furnace, Items.DIAMOND);
                        return null;
                    }, "the inputs cannot make minecraft:diamond");
                    // A furnace has no choice; a stonecutter with stone does.
                    rack.slots().setItem(MachineRackBlockEntity.FIRST_INPUT, new ItemStack(Items.STONE));
                    h.assertTrue(ComputerAccess.machine(h.getLevel(), furnace).choices().isEmpty(), "a furnace offers a choice");
                    rack.slots().setItem(MachineRackBlockEntity.SERVER, dev.rackmount.content.item.MachineServerItem.of(
                            RackmountItems.MACHINE_SERVER.get(), ResourceLocation.fromNamespaceAndPath(Rackmount.MOD_ID, "stonecutter")));
                    List<Item> choices = ComputerAccess.machine(h.getLevel(), furnace).choices();
                    h.assertTrue(choices.contains(Items.STONE_SLAB) && choices.contains(Items.STONE_BRICKS), "choices " + choices);
                    ComputerAccess.setSelected(h.getLevel(), furnace, Items.STONE_SLAB);
                    h.assertTrue(rack.selected() == Items.STONE_SLAB, "selected " + rack.selected());
                    ComputerAccess.setSelected(h.getLevel(), furnace, null);
                    h.assertTrue(rack.selected() == null, "selected " + rack.selected());
                    refused(h, () -> ComputerAccess.machine(h.getLevel(), h.absolutePos(CraftingGameTests.STORAGE)),
                            "no Machine Rack here");
                })
                .thenSucceed();
    }

    // ---- security: a computer acts as the block's placer (§10) ---------------------------------------

    private static final BlockPos CONTROLLER = new BlockPos(1, 1, 1);
    private static final BlockPos SECURITY = new BlockPos(2, 1, 1);
    private static final BlockPos STORAGE = new BlockPos(3, 1, 1);
    private static final BlockPos TERMINAL = new BlockPos(4, 1, 1);
    private static final BlockPos MACHINE = new BlockPos(5, 1, 1);

    @GameTest(template = "empty", batch = "computer15", timeoutTicks = 400)
    public static void computerActsAsThePlacer(GameTestHelper h) {
        UUID owner = UUID.randomUUID();
        UUID builder = UUID.randomUUID(); // VIEW + BUILD only
        h.setBlock(CONTROLLER, RackmountBlocks.CONTROLLER.get());
        h.setBlock(SECURITY, RackmountBlocks.SECURITY_RACK.get());
        h.setBlock(STORAGE, RackmountBlocks.STORAGE_RACK.get());
        h.setBlock(TERMINAL, RackmountBlocks.TERMINAL.get());
        h.setBlock(MACHINE, RackmountBlocks.MACHINE_RACK.get());
        RuntimeGameTests.powerEachTick(h, CONTROLLER);
        Placers placers = Placers.get(h.getLevel());
        BlockPos terminal = h.absolutePos(TERMINAL);
        BlockPos machine = h.absolutePos(MACHINE);
        placers.set(terminal, builder);
        placers.set(machine, builder);
        SecurityRackBlockEntity security = h.getBlockEntity(SECURITY);
        security.setOwner(new CardHolder(owner, "owner"));
        security.slots().setItem(0, AccessCardItem.bound(RackmountItems.ACCESS_CARD.get(), new CardHolder(builder, "builder"),
                Permission.mask(Permission.VIEW, Permission.BUILD)));
        ((StorageRackBlockEntity) h.getBlockEntity(STORAGE)).slots().setItem(0, new ItemStack(RackmountItems.STORAGE_SERVERS.get(0).get()));
        ((MachineRackBlockEntity) h.getBlockEntity(MACHINE)).slots().setItem(MachineRackBlockEntity.SERVER,
                MachineServerItem.of(RackmountItems.MACHINE_SERVER.get(), ResourceLocation.fromNamespaceAndPath(Rackmount.MOD_ID, "furnace")));
        h.startSequence()
                .thenWaitUntil(() -> {
                    h.assertTrue(NetworkManager.get(h.getLevel()).power(h.absolutePos(CONTROLLER)).map(p -> p.online()).orElse(false),
                            "network not online yet");
                    h.assertTrue(((StorageRackBlockEntity) h.getBlockEntity(STORAGE)).slotState(0) == ServerSlotState.MOUNTED, "not mounted");
                })
                .thenExecute(() -> {
                    // The builder may look but not craft or configure.
                    h.assertTrue(ComputerAccess.status(h.getLevel(), terminal).online(), "status not readable");
                    h.assertTrue(ComputerAccess.jobs(h.getLevel(), terminal).isEmpty(), "jobs not readable");
                    refused(h, () -> ComputerAccess.cancel(h.getLevel(), terminal, 1), "permission denied: craft");
                    refused(h, () -> {
                        ComputerAccess.craft(h.getLevel(), terminal, Items.PISTON, 1, "Computer #1", res -> { });
                        return null;
                    }, "permission denied: craft");
                    h.assertTrue(ComputerAccess.machine(h.getLevel(), machine).type().isPresent(), "machine not readable");
                    refused(h, () -> {
                        ComputerAccess.setAutoSleep(h.getLevel(), machine, false);
                        return null;
                    }, "permission denied: configure");
                    // Placed by the owner: allowed.
                    placers.set(terminal, owner);
                    placers.set(machine, owner);
                    h.assertFalse(ComputerAccess.cancel(h.getLevel(), terminal, 1), "cancelled a job that is not there");
                    ComputerAccess.setAutoSleep(h.getLevel(), machine, false);
                    // Placer unknown on a secured network: nothing.
                    placers.remove(terminal);
                    refused(h, () -> ComputerAccess.status(h.getLevel(), terminal), "permission denied: view");
                    refused(h, () -> ComputerAccess.craftables(h.getLevel(), terminal), "permission denied: view");
                })
                .thenSucceed();
    }
}
