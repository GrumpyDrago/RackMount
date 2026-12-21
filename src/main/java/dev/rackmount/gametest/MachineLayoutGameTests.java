package dev.rackmount.gametest;

import dev.rackmount.Rackmount;
import dev.rackmount.content.RackmountBlocks;
import dev.rackmount.content.RackmountItems;
import dev.rackmount.content.blockentity.MachineRackBlockEntity;
import dev.rackmount.content.blockentity.ServerSlotState;
import dev.rackmount.content.blockentity.StorageRackBlockEntity;
import dev.rackmount.content.item.MachineServerItem;
import dev.rackmount.content.menu.MachineRackMenu;
import dev.rackmount.data.ServerType;
import dev.rackmount.data.ServerTypes;
import dev.rackmount.processing.MachineHandler;
import dev.rackmount.processing.MachineHandlers;
import dev.rackmount.storage.ItemKey;
import dev.rackmount.world.NetworkManager;
import dev.rackmount.world.RackNetwork;
import dev.rackmount.world.RuntimeService;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * Phase 17 (DESIGN.md §7.6): a rack has the slots of the machine its server simulates. Swapping in
 * a server with fewer slots moves what no longer fits into network storage, or drops it, and
 * nothing is lost or made (CLAUDE.md rule 5). The Assembler crafts from its own 3x3 grid. Racks
 * saved with the old fixed slots load with their outputs in place.
 */
@GameTestHolder(Rackmount.MOD_ID)
@PrefixGameTestTemplate(false)
public final class MachineLayoutGameTests {

    private static final BlockPos CONTROLLER = new BlockPos(1, 1, 1);
    private static final BlockPos STORAGE = new BlockPos(1, 1, 2);
    private static final BlockPos RACK = new BlockPos(2, 1, 1);

    private MachineLayoutGameTests() {
    }

    private static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath(Rackmount.MOD_ID, path);
    }

    private static ItemStack server(String type) {
        return MachineServerItem.of(RackmountItems.MACHINE_SERVER.get(), id(type));
    }

    private static MachineHandler.Layout layout(String type) {
        ServerType t = ServerTypes.get(id(type)).orElseThrow(() -> new GameTestAssertException("no type " + type));
        return MachineHandlers.get(t.handler()).orElseThrow().layout(t);
    }

    private static MachineRackBlockEntity rack(GameTestHelper h) {
        return h.getBlockEntity(RACK);
    }

    /** Controller, a Storage Rack with an Item Storage Server, and a Machine Rack; powered every tick. */
    private static void build(GameTestHelper h) {
        h.setBlock(CONTROLLER, RackmountBlocks.CONTROLLER.get());
        h.setBlock(STORAGE, RackmountBlocks.STORAGE_RACK.get());
        h.setBlock(RACK, RackmountBlocks.MACHINE_RACK.get());
        RuntimeGameTests.powerEachTick(h, CONTROLLER);
        StorageRackBlockEntity storage = h.getBlockEntity(STORAGE);
        storage.slots().setItem(0, new ItemStack(RackmountItems.STORAGE_SERVERS.get(0).get()));
    }

    private static void ready(GameTestHelper h) {
        h.assertTrue(NetworkManager.get(h.getLevel()).power(h.absolutePos(CONTROLLER)).map(p -> p.online()).orElse(false),
                "network not online yet");
        StorageRackBlockEntity storage = h.getBlockEntity(STORAGE);
        h.assertTrue(storage.slotState(0) == ServerSlotState.MOUNTED, "storage not mounted");
        int known = NetworkManager.get(h.getLevel()).machineCount(h.absolutePos(CONTROLLER)).orElse(-1);
        h.assertTrue(known == 1, "network knows " + known + " Machine Racks");
    }

    private static <T> CompletableFuture<T> query(GameTestHelper h, Function<RackNetwork, T> q) {
        var host = NetworkManager.get(h.getLevel()).host(h.absolutePos(CONTROLLER))
                .orElseThrow(() -> new GameTestAssertException("network not running"));
        return RuntimeService.get(h.getLevel().getServer()).query(host, q);
    }

    private static int count(MachineRackBlockEntity rack, Item item) {
        int n = 0;
        for (int i = MachineRackBlockEntity.FIRST_INPUT; i < MachineRackBlockEntity.SLOTS; i++) {
            if (rack.slots().getItem(i).is(item)) {
                n += rack.slots().getItem(i).getCount();
            }
        }
        return n;
    }

    /** Built-in types have their machines' slots, and the rack screen shows exactly those. */
    @GameTest(template = "empty", batch = "slots17", timeoutTicks = 100)
    public static void layoutsMatchTheMachines(GameTestHelper h) {
        h.assertTrue(layout("furnace").equals(new MachineHandler.Layout(1, 1, java.util.List.of())), "furnace " + layout("furnace"));
        h.assertTrue(layout("stonecutter").equals(new MachineHandler.Layout(1, 1, java.util.List.of())), "stonecutter");
        h.assertTrue(layout("smithing_table").equals(new MachineHandler.Layout(3, 1, java.util.List.of())), "smithing table");
        h.assertTrue(layout("assembler").equals(new MachineHandler.Layout(9, 2, java.util.List.of())), "assembler");
        h.setBlock(RACK, RackmountBlocks.MACHINE_RACK.get());
        MachineRackBlockEntity rack = rack(h);
        h.assertTrue(rack.layout().equals(MachineRackBlockEntity.EMPTY_LAYOUT), "a new rack has slots: " + rack.layout());
        h.assertTrue(!rack.slots().canPlaceItem(MachineRackBlockEntity.FIRST_INPUT, new ItemStack(Items.IRON_ORE)),
                "a rack without a server takes inputs");
        rack.slots().setItem(MachineRackBlockEntity.SERVER, server("smithing_table"));
        h.assertTrue(rack.layout().equals(layout("smithing_table")), "smithing rack " + rack.layout());
        h.assertTrue(rack.slots().canPlaceItem(MachineRackBlockEntity.FIRST_INPUT + 2, new ItemStack(Items.IRON_INGOT))
                && !rack.slots().canPlaceItem(MachineRackBlockEntity.FIRST_INPUT + 3, new ItemStack(Items.IRON_INGOT)),
                "smithing rack input slots");
        Player player = h.makeMockPlayer(GameType.SURVIVAL);
        MachineRackMenu menu = new MachineRackMenu(1, player.getInventory(), rack);
        h.assertTrue(menu.rackSlots() == 1 + 3 + 1 && menu.slots.size() == 1 + 3 + 1 + 36, "menu slots " + menu.slots.size());
        // The server leaves: the rack keeps its slots and items until another server comes.
        rack.slots().setItem(MachineRackBlockEntity.FIRST_INPUT + 2, new ItemStack(Items.EMERALD));
        rack.slots().setItem(MachineRackBlockEntity.SERVER, ItemStack.EMPTY);
        h.assertTrue(rack.layout().equals(layout("smithing_table")) && count(rack, Items.EMERALD) == 1,
                "the rack changed without a server");
        h.succeed();
    }

    /**
     * A smithing server (3 inputs) swapped for a furnace (1 input): the second and third inputs go
     * into network storage, the first stays. Nothing is lost or made.
     */
    @GameTest(template = "empty", batch = "slots17", timeoutTicks = 600)
    public static void swapMovesWhatNoLongerFitsIntoStorage(GameTestHelper h) {
        build(h);
        long[] stored = {-1, -1};
        h.startSequence()
                .thenWaitUntil(() -> ready(h))
                .thenExecute(() -> {
                    MachineRackBlockEntity rack = rack(h);
                    rack.slots().setItem(MachineRackBlockEntity.SERVER, server("smithing_table"));
                    rack.slots().setItem(MachineRackBlockEntity.FIRST_INPUT, new ItemStack(Items.DIRT, 5));
                    rack.slots().setItem(MachineRackBlockEntity.FIRST_INPUT + 1, new ItemStack(Items.GOLD_INGOT, 3));
                    rack.slots().setItem(MachineRackBlockEntity.FIRST_INPUT + 2, new ItemStack(Items.EMERALD, 2));
                })
                .thenIdle(5)
                .thenExecute(() -> rack(h).slots().setItem(MachineRackBlockEntity.SERVER, server("furnace")))
                .thenExecute(() -> {
                    MachineRackBlockEntity rack = rack(h);
                    h.assertTrue(rack.layout().equals(layout("furnace")), "furnace rack " + rack.layout());
                    h.assertTrue(count(rack, Items.DIRT) == 5 && count(rack, Items.GOLD_INGOT) == 0 && count(rack, Items.EMERALD) == 0,
                            "rack still holds what no longer fits");
                })
                .thenWaitUntil(() -> {
                    if (stored[0] < 0) {
                        query(h, n -> n.accessibleItems().map(s -> s.available(ItemKey.of(new ItemStack(Items.GOLD_INGOT)))).orElse(-1L))
                                .thenAccept(v -> stored[0] = v);
                        query(h, n -> n.accessibleItems().map(s -> s.available(ItemKey.of(new ItemStack(Items.EMERALD)))).orElse(-1L))
                                .thenAccept(v -> stored[1] = v);
                    }
                    h.assertTrue(stored[0] >= 0 && stored[1] >= 0, "waiting for storage");
                })
                .thenExecute(() -> {
                    h.assertTrue(stored[0] == 3 && stored[1] == 2, "storage holds " + stored[0] + " gold, " + stored[1] + " emeralds");
                    h.assertItemEntityCountIs(Items.GOLD_INGOT, RACK, 3, 0);
                    h.assertItemEntityCountIs(Items.EMERALD, RACK, 3, 0);
                })
                .thenSucceed();
    }

    /** Without a running network, what no longer fits drops at the rack. */
    @GameTest(template = "empty", batch = "slots17", timeoutTicks = 100)
    public static void swapWithoutNetworkDrops(GameTestHelper h) {
        h.setBlock(RACK, RackmountBlocks.MACHINE_RACK.get());
        MachineRackBlockEntity rack = rack(h);
        rack.slots().setItem(MachineRackBlockEntity.SERVER, server("assembler"));
        for (int i = 0; i < 9; i++) {
            rack.slots().setItem(MachineRackBlockEntity.FIRST_INPUT + i, new ItemStack(Items.STICK, 1 + i));
        }
        rack.slots().setItem(MachineRackBlockEntity.FIRST_OUTPUT + 1, new ItemStack(Items.BUCKET));
        rack.slots().setItem(MachineRackBlockEntity.SERVER, server("stonecutter"));
        h.assertTrue(count(rack, Items.STICK) == 1 && count(rack, Items.BUCKET) == 0, "rack keeps " + count(rack, Items.STICK)
                + " sticks, " + count(rack, Items.BUCKET) + " buckets");
        h.assertItemEntityCountIs(Items.STICK, RACK, 2, 44); // 2 + 3 + ... + 9
        h.assertItemEntityCountIs(Items.BUCKET, RACK, 2, 1);
        h.succeed();
    }

    /** The Assembler crafts from its own grid: four planks in a square make a crafting table. */
    @GameTest(template = "empty", batch = "slots17", timeoutTicks = 600)
    public static void assemblerCraftsFromItsGrid(GameTestHelper h) {
        build(h);
        h.startSequence()
                .thenWaitUntil(() -> ready(h))
                .thenExecute(() -> {
                    MachineRackBlockEntity rack = rack(h);
                    rack.slots().setItem(MachineRackBlockEntity.SERVER, server("assembler"));
                    for (int slot : new int[] {0, 1, 3, 4}) {
                        rack.slots().setItem(MachineRackBlockEntity.FIRST_INPUT + slot, new ItemStack(Items.OAK_PLANKS, 2));
                    }
                })
                .thenWaitUntil(() -> h.assertTrue(count(rack(h), Items.CRAFTING_TABLE) == 2,
                        "crafting tables " + count(rack(h), Items.CRAFTING_TABLE)))
                .thenExecute(() -> h.assertTrue(count(rack(h), Items.OAK_PLANKS) == 0, "planks left"))
                .thenSucceed();
    }

    /** A rack saved with the old fixed slots (3 inputs, outputs in slots 4..7) loads its outputs as outputs. */
    @GameTest(template = "empty", batch = "slots17", timeoutTicks = 100)
    public static void oldRacksLoadTheirOutputs(GameTestHelper h) {
        h.setBlock(RACK, RackmountBlocks.MACHINE_RACK.get());
        MachineRackBlockEntity rack = rack(h);
        NonNullList<ItemStack> old = NonNullList.withSize(8, ItemStack.EMPTY);
        old.set(0, server("stonecutter"));
        old.set(1, new ItemStack(Items.COBBLESTONE, 5));
        old.set(4, new ItemStack(Items.COBBLESTONE_STAIRS, 3));
        CompoundTag tag = new CompoundTag();
        ContainerHelper.saveAllItems(tag, old, h.getLevel().registryAccess());
        rack.loadWithComponents(tag, h.getLevel().registryAccess());
        h.assertTrue(rack.layout().inputs() == 3 && rack.layout().outputs() == 4, "old layout " + rack.layout());
        h.assertTrue(rack.slots().getItem(MachineRackBlockEntity.FIRST_OUTPUT).is(Items.COBBLESTONE_STAIRS)
                && rack.slots().getItem(MachineRackBlockEntity.FIRST_OUTPUT).getCount() == 3, "outputs not moved");
        rack.settleLayout();
        h.assertTrue(rack.layout().equals(layout("stonecutter")), "settled to " + rack.layout());
        h.assertTrue(rack.inputs().get(0).getCount() == 5 && rack.outputs().get(0).getCount() == 3, "items moved: "
                + rack.inputs() + " " + rack.outputs());
        h.succeed();
    }

    /**
     * A rack saved with Phase 17's slots (9 inputs from 1, outputs from 10, upgrades from 14, a
     * layout but no slot format) loads each section into today's slots (Phase 18).
     */
    @GameTest(template = "empty", batch = "slots17", timeoutTicks = 100)
    public static void phase17RacksLoadTheirSlots(GameTestHelper h) {
        h.setBlock(RACK, RackmountBlocks.MACHINE_RACK.get());
        MachineRackBlockEntity rack = rack(h);
        NonNullList<ItemStack> old = NonNullList.withSize(17, ItemStack.EMPTY);
        old.set(0, server("smithing_table"));
        old.set(1, new ItemStack(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE));
        old.set(2, new ItemStack(Items.DIAMOND_SWORD));
        old.set(10, new ItemStack(Items.NETHERITE_SWORD));
        CompoundTag tag = new CompoundTag();
        ContainerHelper.saveAllItems(tag, old, h.getLevel().registryAccess());
        CompoundTag layoutTag = new CompoundTag();
        layout("smithing_table").write(layoutTag);
        tag.put("layout", layoutTag);
        rack.loadWithComponents(tag, h.getLevel().registryAccess());
        h.assertTrue(rack.layout().equals(layout("smithing_table")), "phase 17 layout " + rack.layout());
        h.assertTrue(rack.inputs().get(0).is(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE) && rack.inputs().get(1).is(Items.DIAMOND_SWORD),
                "inputs " + rack.inputs());
        h.assertTrue(rack.outputs().get(0).is(Items.NETHERITE_SWORD), "outputs " + rack.outputs());
        h.assertTrue(rack.autoSort(), "auto-sort is off on an old rack");
        // Saved again, it loads the same (today's format).
        CompoundTag again = rack.saveWithoutMetadata(h.getLevel().registryAccess());
        rack.loadWithComponents(again, h.getLevel().registryAccess());
        h.assertTrue(rack.outputs().get(0).is(Items.NETHERITE_SWORD) && rack.inputs().get(1).is(Items.DIAMOND_SWORD),
                "reloaded " + rack.inputs() + " " + rack.outputs());
        h.succeed();
    }
}
