package dev.rackmount.gametest;

import dev.rackmount.Rackmount;
import dev.rackmount.content.RackmountBlocks;
import dev.rackmount.content.RackmountItems;
import dev.rackmount.content.block.TerminalBlock;
import dev.rackmount.content.blockentity.ComputeRackBlockEntity;
import dev.rackmount.content.blockentity.MachineRackBlockEntity;
import dev.rackmount.content.blockentity.MachineStatus;
import dev.rackmount.content.blockentity.PatternRackBlockEntity;
import dev.rackmount.content.blockentity.StorageRackBlockEntity;
import dev.rackmount.content.item.EncodedPatternItem;
import dev.rackmount.content.item.MachineServerItem;
import dev.rackmount.core.crafting.CraftPlan;
import dev.rackmount.core.storage.NetworkStorage;
import dev.rackmount.core.storage.StorageTransaction;
import dev.rackmount.crafting.EncodedPattern;
import dev.rackmount.packet.CraftingPayloads;
import dev.rackmount.packet.TerminalContentsPayload;
import dev.rackmount.storage.ItemKey;
import dev.rackmount.world.CraftingJobs;
import dev.rackmount.world.NetworkKey;
import dev.rackmount.world.NetworkManager;
import dev.rackmount.world.RuntimeService;
import dev.rackmount.world.TerminalSession;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.network.payload.AdvancedOpenScreenPayload;

/**
 * Phase 9 acceptance tests (DESIGN.md §15): a multi-step craft completes, cancel returns
 * everything, jobs survive a restart, cycles are detected; plus no Compute Rack, a lent Machine
 * Rack broken mid-batch and a Controller broken mid-job.
 *
 * <p>A row east of the Controller: Storage Rack, Pattern Rack, Compute Rack, an Assembler and a
 * Furnace Machine Rack; the Terminal sits on the Controller. A furnace takes the recipe's 200 ticks per item.
 */
@GameTestHolder(Rackmount.MOD_ID)
@PrefixGameTestTemplate(false)
public final class CraftingGameTests {

    public static final BlockPos CONTROLLER = new BlockPos(1, 1, 1);
    static final BlockPos STORAGE = CONTROLLER.east(1);
    static final BlockPos PATTERNS = CONTROLLER.east(2);
    static final BlockPos COMPUTE = CONTROLLER.east(3);
    static final BlockPos ASSEMBLER = CONTROLLER.east(4);
    public static final BlockPos FURNACE = CONTROLLER.east(5);
    static final BlockPos TERMINAL = CONTROLLER.above(); // stays connected when a rack in the row goes
    private static final ResourceLocation FURNACE_TYPE = ResourceLocation.fromNamespaceAndPath(Rackmount.MOD_ID, "furnace");
    private static final ResourceLocation ASSEMBLER_TYPE = ResourceLocation.fromNamespaceAndPath(Rackmount.MOD_ID, "assembler");

    private CraftingGameTests() {
    }

    // ---- helpers ---------------------------------------------------------------------------------

    public static void build(GameTestHelper h, boolean compute) {
        h.setBlock(CONTROLLER, RackmountBlocks.CONTROLLER.get());
        h.setBlock(STORAGE, RackmountBlocks.STORAGE_RACK.get());
        h.setBlock(PATTERNS, RackmountBlocks.PATTERN_RACK.get());
        h.setBlock(COMPUTE, RackmountBlocks.COMPUTE_RACK.get());
        h.setBlock(ASSEMBLER, RackmountBlocks.MACHINE_RACK.get());
        h.setBlock(FURNACE, RackmountBlocks.MACHINE_RACK.get());
        h.setBlock(TERMINAL, RackmountBlocks.TERMINAL.get());
        RuntimeGameTests.powerEachTick(h, CONTROLLER);
        StorageRackBlockEntity storage = h.getBlockEntity(STORAGE);
        storage.slots().setItem(0, new ItemStack(RackmountItems.STORAGE_SERVERS.get(0).get()));
        if (compute) {
            ComputeRackBlockEntity c = h.getBlockEntity(COMPUTE);
            c.slots().setItem(0, new ItemStack(RackmountItems.COMPUTE_MODULES.get(0).get()));
            c.slots().setItem(ComputeRackBlockEntity.MEMORY_SLOTS, new ItemStack(RackmountItems.COMPUTE_MODULES.get(3).get()));
        }
        machine(h, ASSEMBLER).slots().setItem(MachineRackBlockEntity.SERVER,
                MachineServerItem.of(RackmountItems.MACHINE_SERVER.get(), ASSEMBLER_TYPE));
        machine(h, FURNACE).slots().setItem(MachineRackBlockEntity.SERVER,
                MachineServerItem.of(RackmountItems.MACHINE_SERVER.get(), FURNACE_TYPE));
    }

    public static MachineRackBlockEntity machine(GameTestHelper h, BlockPos pos) {
        return h.getBlockEntity(pos);
    }

    public static void addPatterns(GameTestHelper h, EncodedPattern... patterns) {
        PatternRackBlockEntity rack = h.getBlockEntity(PATTERNS);
        for (int i = 0; i < patterns.length; i++) {
            rack.slots().setItem(i, EncodedPatternItem.of(RackmountItems.ENCODED_PATTERN.get(), patterns[i]));
        }
    }

    private static List<ItemStack> grid(Item... items) {
        List<ItemStack> out = new ArrayList<>();
        for (Item item : items) {
            out.add(item == null ? ItemStack.EMPTY : new ItemStack(item));
        }
        while (out.size() < 9) {
            out.add(ItemStack.EMPTY);
        }
        return out;
    }

    static EncodedPattern planks() {
        return EncodedPattern.crafting(grid(Items.OAK_LOG), List.of(new ItemStack(Items.OAK_PLANKS, 4)));
    }

    static EncodedPattern piston() {
        return EncodedPattern.crafting(grid(Items.OAK_PLANKS, Items.OAK_PLANKS, Items.OAK_PLANKS,
                Items.COBBLESTONE, Items.IRON_INGOT, Items.COBBLESTONE,
                Items.COBBLESTONE, Items.REDSTONE, Items.COBBLESTONE), List.of(new ItemStack(Items.PISTON)));
    }

    static EncodedPattern ironIngot() {
        return EncodedPattern.processing(FURNACE_TYPE, List.of(new ItemStack(Items.RAW_IRON)),
                List.of(new ItemStack(Items.IRON_INGOT)), null);
    }

    static ItemKey key(Item item) {
        return new ItemKey(item, DataComponentPatch.EMPTY);
    }

    private static RuntimeService service(GameTestHelper h) {
        return RuntimeService.get(h.getLevel().getServer());
    }

    private static NetworkKey networkKey(GameTestHelper h) {
        return new NetworkKey(h.getLevel().dimension(), h.absolutePos(CONTROLLER));
    }

    static List<CraftingJobs.Entry> jobs(GameTestHelper h) {
        return CraftingJobs.get(h.getLevel().getServer()).jobs(networkKey(h));
    }

    public static void ready(GameTestHelper h) {
        h.assertTrue(NetworkManager.get(h.getLevel()).power(h.absolutePos(CONTROLLER)).map(p -> p.online()).orElse(false),
                "network not online yet");
        h.assertTrue(NetworkManager.get(h.getLevel()).machineCount(h.absolutePos(CONTROLLER)).orElse(0) == 2,
                "machine racks not registered yet");
    }

    /** Puts items into the network's storage (test setup). */
    static CompletableFuture<Boolean> store(GameTestHelper h, Map<Item, Long> items) {
        var host = NetworkManager.get(h.getLevel()).host(h.absolutePos(CONTROLLER)).orElseThrow();
        return service(h).query(host, net -> net.accessibleItems().map(s -> {
            items.forEach((item, n) -> insert(s, key(item), n));
            return true;
        }).orElse(false));
    }

    private static void insert(NetworkStorage<ItemKey> storage, ItemKey key, long n) {
        StorageTransaction<ItemKey> tx = storage.begin();
        tx.reserveInsertUpTo(key, n).commit();
        tx.commit();
    }

    public static void expectStored(GameTestHelper h, StorageGameTests.Probe<Map<ItemKey, Long>> probe, Map<Item, Long> expected) {
        Map<ItemKey, Long> want = new LinkedHashMap<>();
        expected.forEach((item, n) -> {
            if (n > 0) {
                want.put(key(item), n);
            }
        });
        probe.expect(h, CONTROLLER, net -> net.accessibleItems().map(NetworkStorage::availableSnapshot).orElse(Map.of()),
                want::equals, "storage should hold exactly " + want);
    }

    @SuppressWarnings("removal")
    private static ServerPlayer player(GameTestHelper h) {
        ServerPlayer p = h.makeMockServerPlayerInLevel();
        BlockPos at = h.absolutePos(TERMINAL);
        p.moveTo(at.getX() + 0.5, at.getY() + 1, at.getZ() + 0.5);
        MockPlayers.allow(p, List.of(
                AdvancedOpenScreenPayload.TYPE.id(), TerminalContentsPayload.TYPE.id(), CraftingPayloads.Craftables.TYPE.id(),
                CraftingPayloads.Preview.TYPE.id(), CraftingPayloads.Jobs.TYPE.id()));
        return p;
    }

    public static void removePlayer(GameTestHelper h, ServerPlayer p) {
        if (p != null) {
            p.closeContainer();
            h.getLevel().getServer().getPlayerList().remove(p);
        }
    }

    private static TerminalSession open(GameTestHelper h, ServerPlayer p) {
        return TerminalBlock.open(p, h.getLevel(), h.absolutePos(TERMINAL))
                .orElseThrow(() -> new GameTestAssertException("terminal did not open"));
    }

    private static CraftPlan<ItemKey, EncodedPattern> plan(TerminalSession s) {
        return s.craftPlan().orElseThrow(() -> new GameTestAssertException("no preview yet"));
    }

    private static CraftingJobs.Entry onlyJob(GameTestHelper h) {
        List<CraftingJobs.Entry> jobs = jobs(h);
        h.assertTrue(jobs.size() == 1, jobs.size() + " jobs, expected 1");
        return jobs.get(0);
    }

    public static void noJobs(GameTestHelper h) {
        List<CraftingJobs.Entry> left = jobs(h);
        h.assertTrue(left.isEmpty(), "jobs left: " + left.stream().map(e -> "#" + e.job().id() + " cancelled="
                + e.job().cancelled() + " finished=" + e.job().finished() + " batches=" + e.job().claimIds()
                + " holds=" + e.job().contents()).toList());
    }

    /** A test's mutable state across steps. */
    public static final class State {
        public ServerPlayer player;
        public TerminalSession session;
        public final StorageGameTests.Probe<Map<ItemKey, Long>> probe = new StorageGameTests.Probe<>();
        CompletableFuture<Boolean> stored;
        long until;
    }

    /** Builds, stores {@code items}, opens a Terminal, requests {@code amount} of {@code target}. */
    public static net.minecraft.gametest.framework.GameTestSequence requestCraft(GameTestHelper h, State st, Map<Item, Long> items,
                                                                                 Item target, int amount) {
        return h.startSequence()
                .thenWaitUntil(() -> ready(h))
                .thenExecute(() -> st.stored = store(h, items))
                .thenWaitUntil(() -> h.assertTrue(st.stored.isDone() && st.stored.join(), "items not stored"))
                .thenExecute(() -> {
                    st.player = player(h);
                    st.session = open(h, st.player);
                })
                .thenWaitUntil(() -> h.assertTrue(NetworkManager.get(h.getLevel()).keyAt(h.absolutePos(PATTERNS)).isPresent(),
                        "pattern rack not in the network"))
                .thenIdle(2)
                .thenExecute(() -> st.session.requestCraft(key(target), amount))
                .thenWaitUntil(() -> plan(st.session));
    }

    public static void start(GameTestHelper h, State st) {
        CraftPlan<ItemKey, EncodedPattern> plan = plan(st.session);
        h.assertTrue(plan.status() == CraftPlan.Status.OK, "plan is " + plan.status() + ", missing " + plan.missing()
                + " " + plan.missingTargets());
        st.session.startCraft(st.session.craftPlanId());
    }

    private static int dropped(GameTestHelper h, BlockPos pos, Item item) {
        BlockPos at = h.absolutePos(pos);
        int n = 0;
        for (ItemEntity e : h.getLevel().getEntities(EntityType.ITEM, new AABB(at).inflate(2), e -> e.getItem().is(item))) {
            n += e.getItem().getCount();
        }
        return n;
    }

    // ---- acceptance: a multi-step craft completes ------------------------------------------------

    /** Piston: planks on the Assembler, an iron ingot in the Furnace, then the piston itself. */
    @GameTest(template = "empty", batch = "crafting9", timeoutTicks = 1200)
    public static void multiStepCraftCompletes(GameTestHelper h) {
        build(h, true);
        addPatterns(h, planks(), piston(), ironIngot());
        State st = new State();
        Map<Item, Long> items = Map.of(Items.OAK_LOG, 1L, Items.COBBLESTONE, 4L, Items.RAW_IRON, 1L, Items.REDSTONE, 1L,
                Items.STONE, 5L);
        requestCraft(h, st, items, Items.PISTON, 1)
                .thenExecute(() -> {
                    CraftPlan<ItemKey, EncodedPattern> plan = plan(st.session);
                    h.assertTrue(plan.steps().size() == 3, "plan has " + plan.steps().size() + " steps, expected 3");
                    h.assertTrue(plan.fromStorage().equals(Map.of(key(Items.OAK_LOG), 1L, key(Items.COBBLESTONE), 4L,
                            key(Items.RAW_IRON), 1L, key(Items.REDSTONE), 1L)), "plan takes " + plan.fromStorage());
                    start(h, st);
                })
                .thenWaitUntil(() -> onlyJob(h))
                // While the job runs, its items are out of storage: only the untouched stone stays.
                .thenWaitUntil(() -> expectStored(h, st.probe, Map.of(Items.STONE, 5L)))
                .thenWaitUntil(() -> h.assertTrue(machine(h, FURNACE).status() == MachineStatus.CRAFTING,
                        "furnace not lent to the job"))
                .thenWaitUntil(() -> noJobs(h))
                .thenWaitUntil(() -> expectStored(h, st.probe, Map.of(Items.PISTON, 1L, Items.OAK_PLANKS, 1L, Items.STONE, 5L)))
                .thenExecute(() -> {
                    // Lent racks never touched their own slots.
                    for (BlockPos rack : List.of(ASSEMBLER, FURNACE)) {
                        for (int i = MachineRackBlockEntity.FIRST_INPUT; i < MachineRackBlockEntity.SLOTS; i++) {
                            h.assertTrue(machine(h, rack).slots().getItem(i).isEmpty(), "a lent rack got items in slot " + i);
                        }
                    }
                    h.assertTrue(((ComputeRackBlockEntity) h.getBlockEntity(COMPUTE)).runningJobs() == 0, "compute rack still busy");
                    removePlayer(h, st.player);
                })
                .thenSucceed();
    }

    // ---- acceptance: cancel returns everything ----------------------------------------------------

    /** {@code /rackmount network <id> jobs cancel <job>} works as a Terminal's Cancel (Phase 11). */
    @GameTest(template = "empty", batch = "crafting9", timeoutTicks = 1200)
    public static void adminCommandCancelsJob(GameTestHelper h) {
        build(h, true);
        addPatterns(h, ironIngot());
        State st = new State();
        long[] network = new long[1];
        requestCraft(h, st, Map.of(Items.RAW_IRON, 3L), Items.IRON_INGOT, 3)
                .thenExecute(() -> start(h, st))
                .thenWaitUntil(() -> h.assertTrue(machine(h, FURNACE).status() == MachineStatus.CRAFTING,
                        "furnace not running the batch"))
                .thenExecute(() -> {
                    network[0] = dev.rackmount.world.NetworkAdmin.at(h.getLevel(), h.absolutePos(CONTROLLER)).orElseThrow().id();
                    var server = h.getLevel().getServer();
                    var source = server.createCommandSourceStack().withPermission(4).withSuppressedOutput();
                    var jobs = dev.rackmount.world.NetworkAdmin.jobs(server, network[0]).orElseThrow();
                    h.assertTrue(jobs.size() == 1 && jobs.get(0).target().equals(key(Items.IRON_INGOT)), "jobs " + jobs);
                    server.getCommands().performPrefixedCommand(source,
                            "rackmount network " + network[0] + " jobs cancel " + onlyJob(h).job().id());
                })
                .thenWaitUntil(() -> noJobs(h))
                .thenWaitUntil(() -> expectStored(h, st.probe, Map.of(Items.RAW_IRON, 3L)))
                .thenExecute(() -> {
                    h.assertTrue(dev.rackmount.world.NetworkAdmin.cancelJob(h.getLevel().getServer(), network[0], 12345)
                            .equals(java.util.Optional.of(false)), "cancelled a job that does not exist");
                    removePlayer(h, st.player);
                })
                .thenSucceed();
    }

    @GameTest(template = "empty", batch = "crafting9", timeoutTicks = 1200)
    public static void cancelReturnsEverything(GameTestHelper h) {
        build(h, true);
        addPatterns(h, ironIngot());
        State st = new State();
        requestCraft(h, st, Map.of(Items.RAW_IRON, 3L), Items.IRON_INGOT, 3)
                .thenExecute(() -> start(h, st))
                .thenWaitUntil(() -> h.assertTrue(machine(h, FURNACE).status() == MachineStatus.CRAFTING,
                        "furnace not running the batch"))
                .thenExecute(() -> st.session.cancelJob(onlyJob(h).job().id()))
                .thenWaitUntil(() -> noJobs(h))
                .thenWaitUntil(() -> expectStored(h, st.probe, Map.of(Items.RAW_IRON, 3L)))
                .thenExecute(() -> st.until = h.getTick() + 260)
                // The cancelled batch never finishes later: no ingot appears, nothing is lost.
                .thenWaitUntil(() -> h.assertTrue(h.getTick() >= st.until, "waiting past the furnace time"))
                .thenWaitUntil(() -> expectStored(h, st.probe, Map.of(Items.RAW_IRON, 3L)))
                .thenExecute(() -> {
                    h.assertTrue(machine(h, FURNACE).status() != MachineStatus.CRAFTING, "furnace still lent");
                    removePlayer(h, st.player);
                })
                .thenSucceed();
    }

    // ---- acceptance: jobs survive restart --------------------------------------------------------

    @GameTest(template = "empty", batch = "crafting9_restart", timeoutTicks = 1600)
    public static void jobsSurviveRestart(GameTestHelper h) {
        build(h, true);
        addPatterns(h, ironIngot());
        State st = new State();
        requestCraft(h, st, Map.of(Items.RAW_IRON, 2L), Items.IRON_INGOT, 2)
                .thenExecute(() -> start(h, st))
                .thenWaitUntil(() -> h.assertTrue(machine(h, FURNACE).status() == MachineStatus.CRAFTING,
                        "furnace not running the batch"))
                .thenExecute(() -> {
                    removePlayer(h, st.player);
                    // Save, stop the network as a server stop does, load the saved jobs, start again.
                    CraftingJobs data = CraftingJobs.get(h.getLevel().getServer());
                    var registries = h.getLevel().registryAccess();
                    CompoundTag saved = data.save(new CompoundTag(), registries);
                    NetworkManager.get(h.getLevel()).restartNetwork(h.absolutePos(CONTROLLER));
                    CraftingJobs loaded = CraftingJobs.load(saved, registries);
                    h.getLevel().getServer().overworld().getDataStorage().set(CraftingJobs.NAME, loaded);
                    h.assertTrue(loaded.jobs(networkKey(h)).size() == 1, "the job was not saved");
                    h.assertTrue(loaded.jobs(networkKey(h)).get(0).job().contents().equals(Map.of(key(Items.RAW_IRON), 2L)),
                            "saved job holds " + loaded.jobs(networkKey(h)).get(0).job().contents());
                })
                .thenWaitUntil(() -> ready(h))
                .thenWaitUntil(() -> noJobs(h))
                .thenWaitUntil(() -> expectStored(h, st.probe, Map.of(Items.IRON_INGOT, 2L)))
                .thenSucceed();
    }

    /**
     * A job holding an item whose mod is gone keeps that entry exactly as saved (storage does the
     * same, DESIGN.md §8.2) instead of dropping it, and is not removed while it holds it.
     */
    @GameTest(template = "empty", batch = "crafting9")
    public static void unreadableJobItemsAreKept(GameTestHelper h) {
        var registries = h.getLevel().registryAccess();
        var ops = registries.createSerializationContext(net.minecraft.nbt.NbtOps.INSTANCE);
        CompoundTag gone = new CompoundTag();
        CompoundTag goneKey = new CompoundTag();
        goneKey.putString("id", "removedmod:gizmo");
        gone.put("key", goneKey);
        gone.putLong("amount", 7);
        net.minecraft.nbt.ListTag items = CraftingJobs.saveItems(Map.of(key(Items.RAW_IRON), 2L), ops);
        items.add(gone.copy());
        CompoundTag job = new CompoundTag();
        job.putLong("id", 1);
        job.put("target", ItemKey.CODEC.encodeStart(ops, key(Items.IRON_INGOT)).getOrThrow());
        job.putLong("amount", 2);
        job.put("steps", new net.minecraft.nbt.ListTag());
        job.put("items", items);
        net.minecraft.nbt.ListTag jobs = new net.minecraft.nbt.ListTag();
        jobs.add(job);
        CompoundTag network = new CompoundTag();
        network.putString("dimension", "minecraft:overworld");
        network.putLong("pos", 0L);
        network.put("jobs", jobs);
        net.minecraft.nbt.ListTag networks = new net.minecraft.nbt.ListTag();
        networks.add(network);
        CompoundTag saved = new CompoundTag();
        saved.put("networks", networks);

        CraftingJobs loaded = CraftingJobs.load(saved, registries);
        var netKey = new dev.rackmount.world.NetworkKey(net.minecraft.world.level.Level.OVERWORLD, BlockPos.ZERO);
        h.assertTrue(loaded.jobs(netKey).size() == 1, "the job was dropped");
        CraftingJobs.Entry entry = loaded.jobs(netKey).get(0);
        h.assertTrue(entry.holdsUnreadable(), "the unreadable item was not kept");
        h.assertTrue(entry.job().cancelled(), "a job missing items must be cancelled");
        h.assertTrue(entry.job().contents().equals(Map.of(key(Items.RAW_IRON), 2L)), "readable items: " + entry.job().contents());

        CompoundTag again = loaded.save(new CompoundTag(), registries);
        String text = again.toString();
        h.assertTrue(text.contains("removedmod:gizmo") && text.contains("7L"), "not saved back: " + text);
        // Found in the debug pass: once its readable items are back, it must not count as being
        // returned, or the per-tick skip (DESIGN.md §16.6) is off for good.
        h.assertTrue(dev.rackmount.world.CraftingWork.returning(entry), "returning while it holds readable items");
        entry.job().takeBuffer();
        h.assertFalse(dev.rackmount.world.CraftingWork.returning(entry), "a job left with only unreadable items counts as returning");
        h.succeed();
    }

    // ---- acceptance: cycles are detected ---------------------------------------------------------

    @GameTest(template = "empty", batch = "crafting9", timeoutTicks = 400)
    public static void cyclesAreDetected(GameTestHelper h) {
        build(h, true);
        EncodedPattern block = EncodedPattern.crafting(grid(Items.IRON_INGOT, Items.IRON_INGOT, Items.IRON_INGOT,
                Items.IRON_INGOT, Items.IRON_INGOT, Items.IRON_INGOT, Items.IRON_INGOT, Items.IRON_INGOT, Items.IRON_INGOT),
                List.of(new ItemStack(Items.IRON_BLOCK)));
        EncodedPattern ingots = EncodedPattern.crafting(grid(Items.IRON_BLOCK), List.of(new ItemStack(Items.IRON_INGOT, 9)));
        addPatterns(h, block, ingots);
        State st = new State();
        requestCraft(h, st, Map.of(Items.STONE, 1L), Items.IRON_BLOCK, 1)
                .thenExecute(() -> {
                    CraftPlan<ItemKey, EncodedPattern> plan = plan(st.session);
                    h.assertTrue(plan.status() == CraftPlan.Status.CYCLE, "plan is " + plan.status() + ", expected CYCLE");
                    st.session.startCraft(st.session.craftPlanId());
                })
                .thenIdle(20)
                .thenExecute(() -> {
                    noJobs(h);
                    removePlayer(h, st.player);
                })
                .thenWaitUntil(() -> expectStored(h, st.probe, Map.of(Items.STONE, 1L)))
                .thenSucceed();
    }

    // ---- no Compute Rack: the craft does not start -------------------------------------------------

    @GameTest(template = "empty", batch = "crafting9", timeoutTicks = 400)
    public static void noComputeNoJob(GameTestHelper h) {
        build(h, false);
        addPatterns(h, ironIngot());
        State st = new State();
        requestCraft(h, st, Map.of(Items.RAW_IRON, 1L), Items.IRON_INGOT, 1)
                .thenExecute(() -> {
                    h.assertTrue(plan(st.session).status() == CraftPlan.Status.OK, "plan should be fine");
                    st.session.startCraft(st.session.craftPlanId());
                })
                .thenIdle(20)
                .thenExecute(() -> {
                    noJobs(h);
                    removePlayer(h, st.player);
                })
                .thenWaitUntil(() -> expectStored(h, st.probe, Map.of(Items.RAW_IRON, 1L)))
                .thenSucceed();
    }

    // ---- a lent rack broken mid-batch: its batch goes back to the job -------------------------------

    @GameTest(template = "empty", batch = "crafting9", timeoutTicks = 800)
    public static void brokenLentRackReturnsItsBatch(GameTestHelper h) {
        build(h, true);
        addPatterns(h, ironIngot());
        State st = new State();
        requestCraft(h, st, Map.of(Items.RAW_IRON, 2L), Items.IRON_INGOT, 2)
                .thenExecute(() -> start(h, st))
                .thenWaitUntil(() -> h.assertTrue(machine(h, FURNACE).status() == MachineStatus.CRAFTING,
                        "furnace not running the batch"))
                .thenExecute(() -> h.destroyBlock(FURNACE))
                .thenIdle(5)
                .thenExecute(() -> {
                    CraftingJobs.Entry job = onlyJob(h);
                    h.assertTrue(job.job().claimIds().isEmpty(), "the batch was not released");
                    h.assertTrue(job.job().contents().equals(Map.of(key(Items.RAW_IRON), 2L)),
                            "job holds " + job.job().contents());
                    h.assertTrue(dropped(h, FURNACE, Items.RAW_IRON) == 0, "the job's items dropped with the rack");
                    st.session.cancelJob(job.job().id());
                })
                .thenWaitUntil(() -> noJobs(h))
                .thenWaitUntil(() -> expectStored(h, st.probe, Map.of(Items.RAW_IRON, 2L)))
                .thenExecute(() -> removePlayer(h, st.player))
                .thenSucceed();
    }

    // ---- a lent rack's fluids (DESIGN.md §7.3) ------------------------------------------------------

    /**
     * A rack with the test-only fluid type is lent to a job: it takes the batch's water from its fluid
     * tank, its lava goes to fluid storage and the job gets the clay; its own slots stay empty.
     */
    @GameTest(template = "empty", batch = "crafting9_fluid", timeoutTicks = 1200)
    public static void lentRackUsesItsFluidTanks(GameTestHelper h) {
        build(h, true);
        FluidMachineGameTests.install();
        machine(h, FURNACE).slots().setItem(MachineRackBlockEntity.SERVER,
                MachineServerItem.of(RackmountItems.MACHINE_SERVER.get(), FluidMachineGameTests.TYPE));
        ((StorageRackBlockEntity) h.getBlockEntity(STORAGE)).slots().setItem(1, FluidMachineGameTests.fluidServer());
        addPatterns(h, EncodedPattern.processing(FluidMachineGameTests.TYPE, List.of(new ItemStack(Items.SAND)),
                List.of(new ItemStack(Items.CLAY_BALL)), null));
        State st = new State();
        FluidMachineGameTests.Probe fluids = new FluidMachineGameTests.Probe();
        requestCraft(h, st, Map.of(Items.SAND, 2L), Items.CLAY_BALL, 2)
                .thenExecute(() -> start(h, st))
                .thenWaitUntil(() -> h.assertTrue(machine(h, FURNACE).status() == MachineStatus.NO_FLUID,
                        "lent rack without water is " + machine(h, FURNACE).status()))
                .thenWaitUntil(() -> h.assertTrue(((StorageRackBlockEntity) h.getBlockEntity(STORAGE)).slotState(1)
                        == dev.rackmount.content.blockentity.ServerSlotState.MOUNTED, "fluid server not mounted"))
                .thenExecute(() -> FluidMachineGameTests.store(h, FluidMachineGameTests.WATER, 1_000))
                .thenWaitUntil(() -> noJobs(h))
                .thenWaitUntil(() -> expectStored(h, st.probe, Map.of(Items.CLAY_BALL, 2L)))
                .thenWaitUntil(() -> fluids.expect(h, FluidMachineGameTests.stored(FluidMachineGameTests.LAVA), v -> v == 200,
                        "the batch's lava should be in storage"))
                .thenExecute(() -> {
                    for (int i = MachineRackBlockEntity.FIRST_INPUT; i < MachineRackBlockEntity.SLOTS; i++) {
                        h.assertTrue(machine(h, FURNACE).slots().getItem(i).isEmpty(), "a lent rack got items in slot " + i);
                    }
                    h.assertTrue(machine(h, FURNACE).fluidAmount() == 500, "fluid tank holds " + machine(h, FURNACE).fluidAmount());
                    machine(h, FURNACE).slots().removeItemNoUpdate(MachineRackBlockEntity.SERVER);
                })
                .thenWaitUntil(() -> fluids.expect(h, FluidMachineGameTests.stored(FluidMachineGameTests.WATER), v -> v == 500,
                        "the tank's water should be back"))
                .thenExecute(() -> removePlayer(h, st.player))
                .thenSucceed();
    }

    // ---- the Controller broken mid-job: the job's items drop there ----------------------------------

    @GameTest(template = "empty", batch = "crafting9", timeoutTicks = 800)
    public static void brokenControllerDropsJobItems(GameTestHelper h) {
        build(h, true);
        addPatterns(h, ironIngot());
        State st = new State();
        requestCraft(h, st, Map.of(Items.RAW_IRON, 3L), Items.IRON_INGOT, 3)
                .thenExecute(() -> start(h, st))
                .thenWaitUntil(() -> h.assertTrue(machine(h, FURNACE).status() == MachineStatus.CRAFTING,
                        "furnace not running the batch"))
                .thenExecute(() -> {
                    removePlayer(h, st.player);
                    h.setBlock(CONTROLLER, Blocks.AIR);
                })
                .thenIdle(5)
                .thenExecute(() -> {
                    noJobs(h);
                    int dropped = dropped(h, CONTROLLER, Items.RAW_IRON);
                    h.assertTrue(dropped == 3, dropped + " raw iron dropped, expected 3");
                    h.assertTrue(dropped(h, CONTROLLER, Items.IRON_INGOT) == 0, "an ingot appeared");
                })
                .thenSucceed();
    }
}
