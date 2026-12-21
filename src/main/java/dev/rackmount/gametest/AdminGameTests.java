package dev.rackmount.gametest;

import dev.rackmount.Rackmount;
import dev.rackmount.config.RackmountConfig;
import dev.rackmount.content.RackmountBlocks;
import dev.rackmount.content.RackmountDataComponents;
import dev.rackmount.content.RackmountItems;
import dev.rackmount.content.block.TerminalBlock;
import dev.rackmount.content.blockentity.InterfaceAdapter;
import dev.rackmount.content.blockentity.MachineRackBlockEntity;
import dev.rackmount.content.blockentity.RackBlockEntity;
import dev.rackmount.content.blockentity.StorageRackBlockEntity;
import dev.rackmount.content.item.MachineServerItem;
import dev.rackmount.content.menu.InterfaceAdapterMenu;
import dev.rackmount.content.menu.TerminalMenu;
import dev.rackmount.core.power.PowerSnapshot;
import dev.rackmount.core.storage.NetworkStorage;
import dev.rackmount.core.storage.StorageTransaction;
import dev.rackmount.crafting.EncodedPattern;
import dev.rackmount.packet.PatternTransferPayload;
import dev.rackmount.packet.ProfilerPayload;
import dev.rackmount.packet.TerminalContentsPayload;
import dev.rackmount.storage.ItemKey;
import dev.rackmount.world.BlockInfo;
import dev.rackmount.world.NetworkAdmin;
import dev.rackmount.world.NetworkManager;
import dev.rackmount.world.Profiler;
import dev.rackmount.world.RuntimeService;
import dev.rackmount.world.StorageRegistry;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.network.payload.AdvancedOpenScreenPayload;

/**
 * Phase 11 acceptance tests (DESIGN.md §15): {@code /rackmount networks} lists size, ports and
 * cost; a recipe viewer's pattern transfer fills the encoder (the JEI and EMI plugins only build
 * the payload, tested here on the server). Also the other admin commands, the profiler's numbers,
 * ghost slots and the Jade tooltip data.
 *
 * <p>A row east of the Controller: Storage Rack, a Furnace Machine Rack, a cable with an Interface Adapter; a
 * Pattern Terminal sits on the Controller.
 */
@GameTestHolder(Rackmount.MOD_ID)
@PrefixGameTestTemplate(false)
public final class AdminGameTests {

    private static final BlockPos CONTROLLER = new BlockPos(1, 1, 1);
    private static final BlockPos STORAGE = CONTROLLER.east(1);
    private static final BlockPos FURNACE = CONTROLLER.east(2);
    private static final BlockPos INTERFACE = CONTROLLER.east(3);
    private static final BlockPos TERMINAL = CONTROLLER.above();
    private static final ResourceLocation FURNACE_TYPE = ResourceLocation.fromNamespaceAndPath(Rackmount.MOD_ID, "furnace");
    private static final ResourceLocation BLAST_TYPE = ResourceLocation.fromNamespaceAndPath(Rackmount.MOD_ID, "blast_furnace");

    private AdminGameTests() {
    }

    // ---- helpers ---------------------------------------------------------------------------------

    private static void build(GameTestHelper h, UUID storageId) {
        h.setBlock(CONTROLLER, RackmountBlocks.CONTROLLER.get());
        h.setBlock(STORAGE, RackmountBlocks.STORAGE_RACK.get());
        h.setBlock(FURNACE, RackmountBlocks.MACHINE_RACK.get());
        Adapters.place(h, INTERFACE, net.minecraft.core.Direction.UP);
        h.setBlock(TERMINAL, RackmountBlocks.PATTERN_TERMINAL.get());
        RuntimeGameTests.powerEachTick(h, CONTROLLER);
        ItemStack server = new ItemStack(RackmountItems.STORAGE_SERVERS.get(0).get());
        server.set(RackmountDataComponents.STORAGE_ID.get(), storageId);
        ((StorageRackBlockEntity) h.getBlockEntity(STORAGE)).slots().setItem(0, server);
        ((MachineRackBlockEntity) h.getBlockEntity(FURNACE)).slots().setItem(MachineRackBlockEntity.SERVER,
                MachineServerItem.of(RackmountItems.MACHINE_SERVER.get(), FURNACE_TYPE));
    }

    private static NetworkManager manager(GameTestHelper h) {
        return NetworkManager.get(h.getLevel());
    }

    private static void ready(GameTestHelper h) {
        h.assertTrue(manager(h).power(h.absolutePos(CONTROLLER)).map(PowerSnapshot::online).orElse(false),
                "network not online yet");
        h.assertTrue(manager(h).machineCount(h.absolutePos(CONTROLLER)).orElse(0) == 1, "machine rack not registered yet");
        h.assertTrue(manager(h).storageStats(h.absolutePos(CONTROLLER)).map(s -> s[0]).orElse(0) == 1,
                "storage server not mounted yet");
    }

    private static NetworkAdmin.Summary summary(GameTestHelper h) {
        return NetworkAdmin.at(h.getLevel(), h.absolutePos(CONTROLLER))
                .orElseThrow(() -> new GameTestAssertException("no network at the Controller"));
    }

    /** A command source that keeps what commands print. */
    private static final class Output implements CommandSource {
        final List<Component> lines = new ArrayList<>();

        @Override
        public void sendSystemMessage(Component message) {
            lines.add(message);
        }

        @Override
        public boolean acceptsSuccess() {
            return true;
        }

        @Override
        public boolean acceptsFailure() {
            return true;
        }

        @Override
        public boolean shouldInformAdmins() {
            return false;
        }

        /** Lines with this translation key. */
        List<Object[]> args(String key) {
            List<Object[]> out = new ArrayList<>();
            for (Component c : lines) {
                collect(c, key, out);
            }
            return out;
        }

        /** Failures come wrapped (red, as a sibling): look through siblings too. */
        private static void collect(Component c, String key, List<Object[]> out) {
            if (c.getContents() instanceof TranslatableContents t && t.getKey().equals(key)) {
                out.add(t.getArgs());
            }
            for (Component sibling : c.getSiblings()) {
                collect(sibling, key, out);
            }
        }

        boolean has(String key) {
            return !args(key).isEmpty();
        }
    }

    private static Output run(GameTestHelper h, String command) {
        Output out = new Output();
        CommandSourceStack source = new CommandSourceStack(out, Vec3.atCenterOf(h.absolutePos(CONTROLLER)), Vec2.ZERO,
                h.getLevel(), 4, "test", Component.literal("test"), h.getLevel().getServer(), null);
        h.getLevel().getServer().getCommands().performPrefixedCommand(source, command);
        return out;
    }

    private static String text(Object arg) {
        return arg instanceof Component c ? c.getString() : String.valueOf(arg);
    }

    /** Every page of {@code /rackmount networks} (other tests' networks are listed too). */
    private static Output allNetworks(GameTestHelper h) {
        Output first = run(h, "rackmount networks");
        Object[] header = first.args("commands.rackmount.networks.header").get(0);
        int pages = Integer.parseInt(text(header[3]));
        for (int page = 2; page <= pages; page++) {
            first.lines.addAll(run(h, "rackmount networks " + page).lines);
        }
        return first;
    }

    /** The {@code /rackmount networks} line of the network at {@code pos}. */
    private static Object[] networkLine(GameTestHelper h, Output out, BlockPos... pos) {
        List<String> at = java.util.Arrays.stream(pos).map(p -> h.absolutePos(p).toShortString()).toList();
        for (Object[] a : out.args("commands.rackmount.networks.line")) {
            if (at.contains(text(a[2]))) {
                return a;
            }
        }
        throw new GameTestAssertException("no line for the network at " + at + " in " + out.lines.size() + " lines");
    }

    @SuppressWarnings("removal")
    private static ServerPlayer player(GameTestHelper h) {
        ServerPlayer p = h.makeMockServerPlayerInLevel();
        BlockPos at = h.absolutePos(TERMINAL);
        p.moveTo(at.getX() + 0.5, at.getY() + 1, at.getZ() + 0.5);
        p.getInventory().clearContent();
        MockPlayers.allow(p, List.of(AdvancedOpenScreenPayload.TYPE.id(), TerminalContentsPayload.TYPE.id(),
                dev.rackmount.packet.CraftingPayloads.Craftables.TYPE.id(), dev.rackmount.packet.CraftingPayloads.Jobs.TYPE.id(),
                ProfilerPayload.TYPE.id()));
        return p;
    }

    private static void remove(GameTestHelper h, ServerPlayer p) {
        if (p != null) {
            p.closeContainer();
            h.getLevel().getServer().getPlayerList().remove(p);
        }
    }

    private static TerminalMenu openPatterns(GameTestHelper h, ServerPlayer p) {
        TerminalBlock.open(p, h.getLevel(), h.absolutePos(TERMINAL))
                .orElseThrow(() -> new GameTestAssertException("pattern terminal did not open"));
        if (p.containerMenu instanceof TerminalMenu m && m.patterns()) {
            return m;
        }
        throw new GameTestAssertException("not a pattern terminal");
    }

    private static ItemKey key(Item item) {
        return new ItemKey(item, DataComponentPatch.EMPTY);
    }

    private static CompletableFuture<Boolean> store(GameTestHelper h, Item item, long n) {
        var host = manager(h).host(h.absolutePos(CONTROLLER)).orElseThrow();
        return RuntimeService.get(h.getLevel().getServer()).query(host, net -> net.accessibleItems().map(s -> {
            StorageTransaction<ItemKey> tx = s.begin();
            tx.reserveInsertUpTo(key(item), n).commit();
            tx.commit();
            return true;
        }).orElse(false));
    }

    private static long inventoryTotal(ServerPlayer p) {
        long n = 0;
        Inventory inv = p.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            n += inv.getItem(i).getCount();
        }
        return n + p.containerMenu.getCarried().getCount();
    }

    // ---- acceptance: /rackmount networks lists size, ports, cost -----------------------------------

    @GameTest(template = "empty", batch = "admin11", timeoutTicks = 400)
    public static void networksListsSizePortsCost(GameTestHelper h) {
        build(h, UUID.randomUUID());
        h.startSequence()
                .thenWaitUntil(() -> ready(h))
                .thenIdle(5)
                .thenExecute(() -> {
                    Output out = allNetworks(h);
                    h.assertTrue(out.has("commands.rackmount.networks.header"), "no header: " + out.lines);
                    Object[] line = networkLine(h, out, CONTROLLER);
                    // Size: the five blocks; ports: what the racks ask for, of the Controller's ports.
                    long ports = 0;
                    for (BlockPos rack : List.of(STORAGE, FURNACE, INTERFACE, TERMINAL)) {
                        ports += ((RackBlockEntity) h.getBlockEntity(rack)).ports();
                    }
                    PowerSnapshot<BlockPos> power = manager(h).power(h.absolutePos(CONTROLLER)).orElseThrow();
                    h.assertTrue(text(line[3]).equals("5"), "size " + text(line[3]) + ", expected 5");
                    h.assertTrue(text(line[4]).equals(Long.toString(ports)), "ports used " + text(line[4]) + ", expected " + ports);
                    h.assertTrue(text(line[5]).equals(Integer.toString(RackmountConfig.CONTROLLER_BASE_PORTS.get())),
                            "port capacity " + text(line[5]));
                    h.assertTrue(text(line[6]).equals(Long.toString(power.draw())) && power.draw() > 0,
                            "cost " + text(line[6]) + ", the network drew " + power.draw());
                    h.assertTrue(text(line[0]).equals("#" + summary(h).id()), "id " + text(line[0]));
                    h.assertTrue(text(line[7]).equals("online"), "state " + text(line[7]));
                })
                .thenSucceed();
    }

    /** A network without a Controller is listed too, without an id. */
    @GameTest(template = "empty", batch = "admin11", timeoutTicks = 200)
    public static void networksListsInertNetworks(GameTestHelper h) {
        h.setBlock(STORAGE, RackmountBlocks.STORAGE_RACK.get());
        h.setBlock(FURNACE, RackmountBlocks.MACHINE_RACK.get());
        h.startSequence()
                .thenWaitUntil(() -> h.assertTrue(manager(h).networkAt(h.absolutePos(STORAGE)).isPresent(), "no network yet"))
                .thenExecute(() -> {
                    Object[] line = networkLine(h, allNetworks(h), STORAGE, FURNACE);
                    h.assertTrue(text(line[0]).equals("-"), "an inert network got an id: " + text(line[0]));
                    h.assertTrue(text(line[3]).equals("2"), "size " + text(line[3]));
                    h.assertTrue(text(line[7]).equals("no Controller") || text(line[7]).contains("no_controller"),
                            "state " + text(line[7]));
                })
                .thenSucceed();
    }

    // ---- admin commands --------------------------------------------------------------------------

    @GameTest(template = "empty", batch = "admin11", timeoutTicks = 400)
    public static void networkInfoReportsStorage(GameTestHelper h) {
        build(h, UUID.randomUUID());
        CompletableFuture<?>[] stored = new CompletableFuture<?>[1];
        Output[] out = new Output[1];
        h.startSequence()
                .thenWaitUntil(() -> ready(h))
                .thenExecute(() -> stored[0] = store(h, Items.COBBLESTONE, 100))
                .thenWaitUntil(() -> h.assertTrue(stored[0].isDone(), "not stored yet"))
                .thenExecute(() -> {
                    out[0] = run(h, "rackmount network " + summary(h).id() + " info");
                    h.assertTrue(out[0].has("commands.rackmount.info.blocks"), "no blocks line: " + out[0].lines);
                    Object[] work = out[0].args("commands.rackmount.info.work").get(0);
                    h.assertTrue(text(work[0]).equals("1") && text(work[1]).equals("1"), "machines/servers " + text(work[0])
                            + "/" + text(work[1]));
                })
                // The storage line comes from the network thread, a tick or so later.
                .thenWaitUntil(() -> {
                    List<Object[]> st = out[0].args("commands.rackmount.info.storage");
                    h.assertTrue(!st.isEmpty(), "storage line not printed yet");
                    h.assertTrue(text(st.get(0)[0]).equals("1") && text(st.get(0)[1]).equals("1") && text(st.get(0)[2]).equals("100"),
                            "storage line " + java.util.Arrays.toString(st.get(0)));
                })
                .thenExecute(() -> {
                    Output none = run(h, "rackmount network 999999 info");
                    h.assertTrue(none.has("commands.rackmount.no_network"), "unknown id accepted: " + none.lines);
                })
                .thenSucceed();
    }

    /** Purge refuses a mounted server, then deletes it once it is out; inspect shows the contents. */
    @GameTest(template = "empty", batch = "admin11", timeoutTicks = 400)
    public static void storageListInspectAndPurge(GameTestHelper h) {
        UUID id = UUID.randomUUID();
        build(h, id);
        StorageRegistry registry = RuntimeService.get(h.getLevel().getServer()).registry();
        CompletableFuture<?>[] stored = new CompletableFuture<?>[1];
        h.startSequence()
                .thenWaitUntil(() -> ready(h))
                .thenExecute(() -> stored[0] = store(h, Items.IRON_INGOT, 7))
                .thenWaitUntil(() -> h.assertTrue(stored[0].isDone(), "not stored yet"))
                .thenExecute(() -> {
                    Output list = run(h, "rackmount storage list 999");
                    h.assertTrue(list.has("commands.rackmount.storage.header"), "no list header");
                    Output refused = run(h, "rackmount storage purge " + id);
                    h.assertTrue(refused.has("commands.rackmount.storage.purge_mounted"), "purged a mounted server: " + refused.lines);
                    h.assertTrue(registry.exists(id), "mounted data gone");
                    h.assertTrue(!registry.purge(id) && registry.exists(id), "the registry purged a mounted unit");
                    // Take the server out: its contents go back to the registry.
                    ((StorageRackBlockEntity) h.getBlockEntity(STORAGE)).slots().setItem(0, ItemStack.EMPTY);
                })
                .thenWaitUntil(() -> h.assertTrue(registry.checkedOutBy(id).isEmpty(), "still mounted"))
                .thenExecute(() -> {
                    h.assertTrue(registry.contents(id).equals(Map.of(key(Items.IRON_INGOT), 7L)),
                            "registry holds " + registry.contents(id));
                    Output inspect = run(h, "rackmount storage inspect " + id);
                    List<Object[]> entries = inspect.args("commands.rackmount.storage.entry");
                    h.assertTrue(entries.size() == 1 && text(entries.get(0)[0]).equals("7"), "inspect shows " + inspect.lines);
                    Output purged = run(h, "rackmount storage purge " + id);
                    h.assertTrue(purged.has("commands.rackmount.storage.purged"), "not purged: " + purged.lines);
                    h.assertTrue(!registry.exists(id), "data still there");
                    Output again = run(h, "rackmount storage purge " + id);
                    h.assertTrue(again.has("commands.rackmount.storage.unknown"), "purged twice: " + again.lines);
                })
                .thenSucceed();
    }

    /** Restart stops the network and starts it again from saved state, under a new id. */
    @GameTest(template = "empty", batch = "admin11", timeoutTicks = 400)
    public static void restartKeepsStorage(GameTestHelper h) {
        build(h, UUID.randomUUID());
        long[] before = new long[1];
        CompletableFuture<?>[] stored = new CompletableFuture<?>[1];
        StorageGameTests.Probe<Long> probe = new StorageGameTests.Probe<>();
        h.startSequence()
                .thenWaitUntil(() -> ready(h))
                .thenExecute(() -> stored[0] = store(h, Items.DIAMOND, 3))
                .thenWaitUntil(() -> h.assertTrue(stored[0].isDone(), "not stored yet"))
                .thenExecute(() -> {
                    before[0] = summary(h).id();
                    Output out = run(h, "rackmount network " + before[0] + " restart");
                    h.assertTrue(out.has("commands.rackmount.restarted"), "not restarted: " + out.lines);
                })
                .thenWaitUntil(() -> {
                    ready(h);
                    h.assertTrue(summary(h).id() != before[0], "same network id after restart");
                })
                .thenWaitUntil(() -> probe.expect(h, CONTROLLER,
                        n -> n.accessibleItems().map(s -> s.available(key(Items.DIAMOND))).orElse(-1L),
                        v -> v == 3, "diamonds after the restart"))
                .thenSucceed();
    }

    @GameTest(template = "empty", batch = "admin11", timeoutTicks = 400)
    public static void teleportGoesToTheController(GameTestHelper h) {
        build(h, UUID.randomUUID());
        ServerPlayer[] p = new ServerPlayer[1];
        h.startSequence()
                .thenWaitUntil(() -> ready(h))
                .thenExecute(() -> {
                    p[0] = player(h);
                    p[0].moveTo(h.absolutePos(CONTROLLER).getX() + 40, 100, h.absolutePos(CONTROLLER).getZ() + 40);
                    CommandSourceStack source = p[0].createCommandSourceStack().withPermission(4).withSuppressedOutput();
                    h.getLevel().getServer().getCommands().performPrefixedCommand(source,
                            "rackmount network " + summary(h).id() + " tp");
                    BlockPos at = h.absolutePos(CONTROLLER);
                    double d = p[0].position().distanceTo(new Vec3(at.getX() + 0.5, at.getY() + 1, at.getZ() + 0.5));
                    h.assertTrue(d < 0.01, "player is " + d + " blocks from the Controller top");
                    remove(h, p[0]);
                })
                .thenSucceed();
    }

    /** Without the permission level, /rackmount does not exist for the source. */
    @GameTest(template = "empty", batch = "admin11", timeoutTicks = 100)
    public static void commandsNeedPermission(GameTestHelper h) {
        Output out = new Output();
        CommandSourceStack source = new CommandSourceStack(out, Vec3.ZERO, Vec2.ZERO, h.getLevel(), 0, "test",
                Component.literal("test"), h.getLevel().getServer(), null);
        h.getLevel().getServer().getCommands().performPrefixedCommand(source, "rackmount networks");
        h.assertTrue(out.args("commands.rackmount.networks.header").isEmpty(), "a non-operator listed networks");
        h.succeed();
    }

    // ---- profiler --------------------------------------------------------------------------------

    @GameTest(template = "empty", batch = "admin11", timeoutTicks = 400)
    public static void profilerReportsTheNetwork(GameTestHelper h) {
        build(h, UUID.randomUUID());
        h.startSequence()
                .thenWaitUntil(() -> ready(h))
                .thenWaitUntil(() -> h.assertTrue(summary(h).ticks().ticksRun() > 20, "not ticked enough yet"))
                .thenExecute(() -> {
                    ProfilerPayload payload = Profiler.payload(h.getLevel().getServer(), true);
                    NetworkAdmin.Summary s = summary(h);
                    ProfilerPayload.Row row = payload.rows().stream().filter(r -> r.id() == s.id()).findFirst()
                            .orElseThrow(() -> new GameTestAssertException("network not in the profiler"));
                    h.assertTrue(row.size() == 5 && row.portsUsed() == s.portsUsed() && row.cost() == s.cost(),
                            "row " + row + " vs " + s);
                    h.assertTrue(row.pos().equals(h.absolutePos(CONTROLLER)), "row at " + row.pos());
                    h.assertTrue(row.netPeak() >= row.netMean() && row.netMean() > 0, "network times " + row.netMean()
                            + "/" + row.netPeak());
                    h.assertTrue(row.mainPeak() >= row.mainMean() && row.mainMean() > 0, "main times " + row.mainMean()
                            + "/" + row.mainPeak());
                    h.assertTrue(payload.threads() == RuntimeService.get(h.getLevel().getServer()).threadCount(), "threads");
                    // The packet keeps every field.
                    RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), h.getLevel().registryAccess());
                    ProfilerPayload.STREAM_CODEC.encode(buf, payload);
                    ProfilerPayload back = ProfilerPayload.STREAM_CODEC.decode(buf);
                    h.assertTrue(back.equals(payload), "profiler payload changed on the wire");
                })
                .thenSucceed();
    }

    // ---- recipe viewer transfer (acceptance: pattern transfer from JEI) ---------------------------

    private static PatternTransferPayload transfer(TerminalMenu m, boolean crafting, Optional<ResourceLocation> recipeType,
                                                   List<ResourceLocation> machines, List<ItemStack> inputs, List<ItemStack> outputs) {
        return new PatternTransferPayload(m.containerId, crafting, recipeType, machines, inputs, outputs);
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

    /**
     * What JEI's "+" sends: a crafting grid becomes a crafting pattern; a smelting recipe picks the
     * Furnace type, a blasting one the Blast Furnace even with the Furnace selected; a recipe known
     * only by its machine picks by machine item; one no server type makes changes nothing. No item
     * moves, and the encoded pattern is what the transfer set up.
     */
    @GameTest(template = "empty", batch = "admin11", timeoutTicks = 400)
    public static void patternTransferFillsTheEncoder(GameTestHelper h) {
        build(h, UUID.randomUUID());
        ServerPlayer[] p = new ServerPlayer[1];
        h.startSequence()
                .thenWaitUntil(() -> ready(h))
                .thenExecute(() -> {
                    p[0] = player(h);
                    TerminalMenu m = openPatterns(h, p[0]);
                    p[0].getInventory().add(new ItemStack(RackmountItems.BLANK_PATTERN.get(), 2));
                    long items = inventoryTotal(p[0]);

                    // Crafting: oak planks from one log in the middle of the grid.
                    m.transfer(p[0], transfer(m, true, Optional.of(ResourceLocation.withDefaultNamespace("crafting")), List.of(),
                            grid(null, null, null, null, Items.OAK_LOG), List.of(new ItemStack(Items.OAK_PLANKS, 4))));
                    h.assertTrue(!m.processing(), "crafting transfer left processing mode on");
                    h.assertTrue(m.ghost(4).is(Items.OAK_LOG) && m.ghost(4).getCount() == 1 && m.ghost(0).isEmpty(),
                            "grid " + m.ghost(0) + " / " + m.ghost(4));
                    EncodedPattern planks = m.encodable();
                    h.assertTrue(planks != null && planks.outputs().size() == 1 && planks.outputs().get(0).is(Items.OAK_PLANKS)
                            && planks.outputs().get(0).getCount() == 4, "crafting pattern makes " + (planks == null ? null : planks.outputs()));

                    // Processing by recipe type: smelting picks the Furnace.
                    m.transfer(p[0], transfer(m, false, Optional.of(ResourceLocation.withDefaultNamespace("smelting")), List.of(),
                            List.of(new ItemStack(Items.RAW_IRON)), List.of(new ItemStack(Items.IRON_INGOT))));
                    h.assertTrue(m.processing() && m.selectedType().equals(Optional.of(FURNACE_TYPE)),
                            "smelting chose " + m.selectedType());
                    EncodedPattern ingot = m.encodable();
                    h.assertTrue(ingot != null && ingot.outputs().get(0).is(Items.IRON_INGOT)
                            && ingot.inputs().size() == 1 && ingot.inputs().get(0).is(Items.RAW_IRON),
                            "processing pattern " + (ingot == null ? null : ingot.inputs() + " -> " + ingot.outputs()));

                    // Blasting: the Furnace is selected but does not fit, so the Blast Furnace is chosen.
                    m.transfer(p[0], transfer(m, false, Optional.of(ResourceLocation.withDefaultNamespace("blasting")), List.of(),
                            List.of(new ItemStack(Items.RAW_GOLD)), List.of(new ItemStack(Items.GOLD_INGOT))));
                    h.assertTrue(m.selectedType().equals(Optional.of(BLAST_TYPE)), "blasting chose " + m.selectedType());
                    h.assertTrue(m.ghost(0).is(Items.RAW_GOLD) && m.ghost(1).isEmpty(), "inputs " + m.ghost(0) + ", " + m.ghost(1));

                    // Known only by its machine (no recipe type): the machine item decides.
                    m.transfer(p[0], transfer(m, false, Optional.empty(), List.of(ResourceLocation.withDefaultNamespace("smoker")),
                            List.of(new ItemStack(Items.BEEF)), List.of(new ItemStack(Items.COOKED_BEEF))));
                    h.assertTrue(m.selectedType().equals(Optional.of(ResourceLocation.fromNamespaceAndPath(Rackmount.MOD_ID, "smoker"))),
                            "machine chose " + m.selectedType());
                    h.assertTrue(m.encodable() != null && m.encodable().outputs().get(0).is(Items.COOKED_BEEF), "beef pattern");

                    // Nothing makes it: the encoder keeps what it had.
                    m.transfer(p[0], transfer(m, false, Optional.of(ResourceLocation.fromNamespaceAndPath("nomod", "nothing")),
                            List.of(), List.of(new ItemStack(Items.DIRT)), List.of(new ItemStack(Items.DIAMOND))));
                    h.assertTrue(m.ghost(0).is(Items.BEEF), "an unknown recipe changed the encoder");

                    h.assertTrue(inventoryTotal(p[0]) == items, "a transfer moved items");
                    // Encode the transferred recipe: one blank becomes the pattern.
                    m.clickMenuButton(p[0], TerminalMenu.BUTTON_ENCODE);
                    h.assertTrue(inventoryTotal(p[0]) == items, "encoding moved inventory items");
                    remove(h, p[0]);
                })
                .thenSucceed();
    }

    /** A dragged ingredient sets a ghost copy: an encoder input, an Interface export filter; nothing else. */
    @GameTest(template = "empty", batch = "admin11", timeoutTicks = 400)
    public static void ghostSlotsTakeDraggedIngredients(GameTestHelper h) {
        build(h, UUID.randomUUID());
        ServerPlayer[] p = new ServerPlayer[1];
        h.startSequence()
                .thenWaitUntil(() -> ready(h))
                .thenExecute(() -> {
                    p[0] = player(h);
                    TerminalMenu m = openPatterns(h, p[0]);
                    long items = inventoryTotal(p[0]);
                    int input = -1;
                    int nonGhost = -1;
                    for (int i = 0; i < m.slots.size(); i++) {
                        if (m.isGhostSlot(i) && input < 0) {
                            input = i;
                        } else if (!m.isGhostSlot(i) && nonGhost < 0) {
                            nonGhost = i;
                        }
                    }
                    h.assertTrue(input >= 0, "no ghost slot");
                    m.setGhost(input, new ItemStack(Items.REDSTONE, 5));
                    h.assertTrue(m.ghost(0).is(Items.REDSTONE) && m.ghost(0).getCount() == 1, "crafting ghost " + m.ghost(0));
                    ItemStack before = m.slots.get(nonGhost).getItem().copy();
                    m.setGhost(nonGhost, new ItemStack(Items.DIAMOND, 64));
                    h.assertTrue(ItemStack.matches(before, m.slots.get(nonGhost).getItem()), "a real slot took a ghost");
                    h.assertTrue(inventoryTotal(p[0]) == items, "a ghost moved items");
                    p[0].closeContainer();

                    InterfaceAdapter rack = Adapters.get(h, INTERFACE, net.minecraft.core.Direction.UP);
                    p[0].openMenu(new net.minecraft.world.SimpleMenuProvider(
                            (id, inv, pl) -> new InterfaceAdapterMenu(id, inv, rack), Component.empty()));
                    InterfaceAdapterMenu im = (InterfaceAdapterMenu) p[0].containerMenu;
                    im.setGhost(InterfaceAdapterMenu.FIRST_STOCK + 2, new ItemStack(Items.COBBLESTONE, 32));
                    h.assertTrue(rack.stock(2).filter().is(Items.COBBLESTONE) && rack.stock(2).amount() == 32,
                            "export filter " + rack.stock(2));
                    im.setGhost(InterfaceAdapterMenu.FIRST_STOCK + 2, new ItemStack(Items.WATER_BUCKET));
                    h.assertTrue(rack.stock(2).fluid(), "a bucket filter is not a fluid filter");
                    im.setGhost(0, new ItemStack(Items.DIAMOND));
                    h.assertTrue(inventoryTotal(p[0]) == items, "a filter moved items");
                    remove(h, p[0]);
                })
                .thenSucceed();
    }

    // ---- Jade tooltip data ------------------------------------------------------------------------

    @GameTest(template = "empty", batch = "admin11", timeoutTicks = 400)
    public static void tooltipDataDescribesBlocks(GameTestHelper h) {
        build(h, UUID.randomUUID());
        h.startSequence()
                .thenWaitUntil(() -> ready(h))
                .thenExecute(() -> {
                    NetworkAdmin.Summary s = summary(h);
                    CompoundTag controller = new CompoundTag();
                    BlockInfo.write(h.getLevel(), h.absolutePos(CONTROLLER), null, controller);
                    h.assertTrue(controller.getLong("net_id") == s.id() && controller.getInt("net_size") == 5
                            && controller.getLong("ports_used") == s.portsUsed(), "controller data " + controller);
                    h.assertTrue(controller.getString("net_status").equals("online"), "status " + controller);
                    h.assertTrue(BlockInfo.lines(controller).size() == 4, "controller lines (with the power rates) " + BlockInfo.lines(controller));

                    CompoundTag machine = new CompoundTag();
                    BlockInfo.write(h.getLevel(), h.absolutePos(FURNACE), h.getBlockEntity(FURNACE), machine);
                    MachineRackBlockEntity be = h.getBlockEntity(FURNACE);
                    h.assertTrue(machine.getString("machine").equals(be.status().key())
                            && machine.getString("machine_item").equals("minecraft:furnace")
                            && machine.getLong("draw") == be.draw(), "machine data " + machine);
                    h.assertTrue(!controller.contains("machine") && !machine.contains("net_size"), "data leaked between blocks");

                    CompoundTag storage = new CompoundTag();
                    BlockInfo.write(h.getLevel(), h.absolutePos(STORAGE), h.getBlockEntity(STORAGE), storage);
                    h.assertTrue(storage.getInt("servers") == 1 && storage.getInt("mounted") == 1, "storage data " + storage);
                })
                .thenSucceed();
    }
}
