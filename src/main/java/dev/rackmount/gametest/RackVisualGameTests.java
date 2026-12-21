package dev.rackmount.gametest;

import dev.rackmount.Rackmount;
import dev.rackmount.content.RackmountBlocks;
import dev.rackmount.content.RackmountItems;
import dev.rackmount.content.blockentity.ComputeRackBlockEntity;
import dev.rackmount.content.blockentity.MachineRackBlockEntity;
import dev.rackmount.content.blockentity.MachineStatus;
import dev.rackmount.content.blockentity.PatternRackBlockEntity;
import dev.rackmount.content.blockentity.ServerSlotState;
import dev.rackmount.content.blockentity.StorageRackBlockEntity;
import dev.rackmount.content.item.EncodedPatternItem;
import dev.rackmount.content.item.MachineServerItem;
import dev.rackmount.crafting.EncodedPattern;
import dev.rackmount.world.NetworkManager;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * Rack visuals (Phase 23, DESIGN.md §3.3): what a rack sends clients follows what is installed and
 * its state, and carries nothing else (no contents, no settings).
 */
@GameTestHolder(Rackmount.MOD_ID)
@PrefixGameTestTemplate(false)
public final class RackVisualGameTests {

    private static final BlockPos CONTROLLER = new BlockPos(1, 1, 1);
    private static final BlockPos STORAGE = new BlockPos(1, 1, 2);
    private static final BlockPos MACHINE = new BlockPos(2, 1, 1);
    private static final BlockPos COMPUTE = new BlockPos(0, 1, 1);
    private static final BlockPos PATTERNS = new BlockPos(1, 1, 0);
    private static final ResourceLocation FURNACE = ResourceLocation.fromNamespaceAndPath(Rackmount.MOD_ID, "furnace");

    private RackVisualGameTests() {
    }

    private static void build(GameTestHelper h) {
        h.setBlock(CONTROLLER, RackmountBlocks.CONTROLLER.get());
        h.setBlock(STORAGE, RackmountBlocks.STORAGE_RACK.get());
        h.setBlock(MACHINE, RackmountBlocks.MACHINE_RACK.get());
        h.setBlock(COMPUTE, RackmountBlocks.COMPUTE_RACK.get());
        h.setBlock(PATTERNS, RackmountBlocks.PATTERN_RACK.get());
        RuntimeGameTests.powerEachTick(h, CONTROLLER);
    }

    private static void online(GameTestHelper h) {
        h.assertTrue(NetworkManager.get(h.getLevel()).power(h.absolutePos(CONTROLLER)).map(p -> p.online()).orElse(false),
                "network not online yet");
    }

    private static byte shown(GameTestHelper h, BlockPos pos, int bay) {
        byte[] v = ((dev.rackmount.content.blockentity.RackBlockEntity) h.getBlockEntity(pos)).shownVisual();
        return bay < v.length ? v[bay] : -1;
    }

    private static MachineStatus machineShown(GameTestHelper h) {
        return MachineStatus.byId(shown(h, MACHINE, 0));
    }

    /**
     * Storage bays show their servers' mount state; Compute bays their modules (working while a job
     * runs); Pattern bays their patterns. Each changes when the rack does.
     */
    @GameTest(template = "empty", batch = "visuals23", timeoutTicks = 400)
    public static void baysFollowWhatIsInstalled(GameTestHelper h) {
        build(h);
        h.startSequence()
                .thenWaitUntil(() -> online(h))
                .thenExecute(() -> {
                    StorageRackBlockEntity storage = h.getBlockEntity(STORAGE);
                    storage.slots().setItem(2, new ItemStack(RackmountItems.STORAGE_SERVERS.get(0).get()));
                    ComputeRackBlockEntity compute = h.getBlockEntity(COMPUTE);
                    compute.slots().setItem(ComputeRackBlockEntity.MEMORY_SLOTS, new ItemStack(RackmountItems.COMPUTE_MODULES.get(0).get()));
                    PatternRackBlockEntity patterns = h.getBlockEntity(PATTERNS);
                    patterns.slots().setItem(4, EncodedPatternItem.of(RackmountItems.ENCODED_PATTERN.get(),
                            EncodedPattern.processing(FURNACE, List.of(new ItemStack(Items.RAW_IRON)), List.of(new ItemStack(Items.IRON_INGOT)), null)));
                })
                .thenWaitUntil(() -> h.assertTrue(shown(h, STORAGE, 2) == ServerSlotState.MOUNTED.ordinal(),
                        "storage bay 2 shows " + shown(h, STORAGE, 2)))
                .thenExecute(() -> {
                    h.assertTrue(shown(h, STORAGE, 0) == ServerSlotState.EMPTY.ordinal() && shown(h, STORAGE, 7) == 0,
                            "an empty storage bay shows a server");
                    h.assertTrue(shown(h, COMPUTE, ComputeRackBlockEntity.MEMORY_SLOTS) == 1 && shown(h, COMPUTE, 0) == 0,
                            "compute bays " + java.util.Arrays.toString(((ComputeRackBlockEntity) h.getBlockEntity(COMPUTE)).shownVisual()));
                    h.assertTrue(shown(h, PATTERNS, 4) == 1 && shown(h, PATTERNS, 0) == 0, "pattern bays");
                    ((ComputeRackBlockEntity) h.getBlockEntity(COMPUTE)).setRunningJobs(1);
                    h.assertTrue(shown(h, COMPUTE, ComputeRackBlockEntity.MEMORY_SLOTS) == 2, "a working module does not show it");
                    ((ComputeRackBlockEntity) h.getBlockEntity(COMPUTE)).setRunningJobs(0);
                    ((StorageRackBlockEntity) h.getBlockEntity(STORAGE)).slots().removeItemNoUpdate(2);
                    ((PatternRackBlockEntity) h.getBlockEntity(PATTERNS)).slots().removeItemNoUpdate(4);
                    h.assertTrue(shown(h, STORAGE, 2) == ServerSlotState.EMPTY.ordinal(), "a removed server still shows");
                    h.assertTrue(shown(h, PATTERNS, 4) == 0, "a removed pattern still shows");
                    h.assertTrue(shown(h, COMPUTE, ComputeRackBlockEntity.MEMORY_SLOTS) == 1, "the job ended but the module works");
                })
                .thenSucceed();
    }

    /**
     * A Machine Rack shows its machine and its status: no server, then running, then waiting when
     * its inputs run out, and offline when the network stops.
     */
    @GameTest(template = "empty", batch = "visuals23", timeoutTicks = 1200)
    public static void machineFaceFollowsItsStatus(GameTestHelper h) {
        build(h);
        h.startSequence()
                .thenWaitUntil(() -> online(h))
                .thenExecute(() -> {
                    h.assertTrue(machineShown(h) == MachineStatus.NO_SERVER, "without a server: " + machineShown(h));
                    MachineRackBlockEntity rack = h.getBlockEntity(MACHINE);
                    rack.slots().setItem(MachineRackBlockEntity.SERVER, MachineServerItem.of(RackmountItems.MACHINE_SERVER.get(), FURNACE));
                    h.assertTrue(rack.shownIcon().equals("minecraft:furnace"), "icon " + rack.shownIcon());
                    rack.slots().setItem(MachineRackBlockEntity.FIRST_INPUT, new ItemStack(Items.RAW_IRON, 2));
                })
                .thenWaitUntil(() -> h.assertTrue(machineShown(h) == MachineStatus.RUNNING, "status shown " + machineShown(h)))
                .thenWaitUntil(() -> h.assertTrue(machineShown(h) != MachineStatus.RUNNING
                        && ((MachineRackBlockEntity) h.getBlockEntity(MACHINE)).slots().getItem(MachineRackBlockEntity.FIRST_INPUT).isEmpty(),
                        "still running: " + machineShown(h) + ", live " + ((MachineRackBlockEntity) h.getBlockEntity(MACHINE)).status()
                                + ", inputs " + ((MachineRackBlockEntity) h.getBlockEntity(MACHINE)).slots().getItem(MachineRackBlockEntity.FIRST_INPUT)
                                + ", outputs " + ((MachineRackBlockEntity) h.getBlockEntity(MACHINE)).outputs()))
                .thenExecute(() -> {
                    h.assertTrue(Set.of(MachineStatus.IDLE, MachineStatus.SLEEPING).contains(machineShown(h)),
                            "done but shows " + machineShown(h));
                    h.setBlock(CONTROLLER, Blocks.AIR);
                })
                .thenWaitUntil(() -> h.assertTrue(machineShown(h) == MachineStatus.OFFLINE, "after the Controller: " + machineShown(h)))
                .thenSucceed();
    }

    /**
     * What goes to clients is the visual state only: a client copy that reads it keeps nothing of
     * the rack's contents (a full load would empty its slots), and the tag holds no items.
     */
    @GameTest(template = "empty", batch = "visuals23", timeoutTicks = 100)
    public static void clientsGetOnlyTheVisualState(GameTestHelper h) {
        h.setBlock(STORAGE, RackmountBlocks.STORAGE_RACK.get());
        StorageRackBlockEntity storage = h.getBlockEntity(STORAGE);
        storage.slots().setItem(1, new ItemStack(RackmountItems.STORAGE_SERVERS.get(0).get()));
        storage.setStoragePriority(7);
        CompoundTag tag = storage.getUpdateTag(h.getLevel().registryAccess());
        h.assertTrue(tag.getAllKeys().equals(Set.of("visual")), "update tag keys " + tag.getAllKeys());
        h.assertTrue(tag.getByteArray("visual").length == StorageRackBlockEntity.SLOTS
                && tag.getByteArray("visual")[1] == ServerSlotState.OFFLINE.ordinal(), "visual " + tag);
        // A copy elsewhere (as a client's) with its own contents: reading the tag changes only what it shows.
        StorageRackBlockEntity copy = new StorageRackBlockEntity(h.absolutePos(STORAGE).above(5),
                RackmountBlocks.STORAGE_RACK.get().defaultBlockState());
        copy.slots().setItem(5, new ItemStack(RackmountItems.STORAGE_SERVERS.get(0).get()));
        copy.handleUpdateTag(tag, h.getLevel().registryAccess());
        h.assertTrue(!copy.slots().getItem(5).isEmpty() && copy.slots().getItem(1).isEmpty(), "reading the tag loaded contents");
        h.assertTrue(copy.shownVisual()[1] == ServerSlotState.OFFLINE.ordinal() && copy.priority() == RackBlockEntityDefaults.PRIORITY,
                "copy shows " + java.util.Arrays.toString(copy.shownVisual()));
        h.succeed();
    }

    /** The default power priority (RackBlockEntity), named here for the test. */
    private static final class RackBlockEntityDefaults {
        static final int PRIORITY = dev.rackmount.content.blockentity.RackBlockEntity.DEFAULT_PRIORITY;
    }
}
