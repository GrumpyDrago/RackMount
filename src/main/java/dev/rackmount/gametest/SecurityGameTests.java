package dev.rackmount.gametest;

import dev.rackmount.Rackmount;
import dev.rackmount.content.RackmountBlocks;
import dev.rackmount.content.RackmountDataComponents;
import dev.rackmount.content.RackmountItems;
import dev.rackmount.content.block.RackStatus;
import dev.rackmount.content.block.TerminalBlock;
import dev.rackmount.content.blockentity.SecurityRackBlockEntity;
import dev.rackmount.content.blockentity.ServerSlotState;
import dev.rackmount.content.blockentity.StorageRackBlockEntity;
import dev.rackmount.content.item.AccessCardItem;
import dev.rackmount.content.item.WirelessTerminalItem;
import dev.rackmount.content.menu.TerminalMenu;
import dev.rackmount.core.security.Permission;
import dev.rackmount.packet.TerminalContentsPayload;
import dev.rackmount.security.CardHolder;
import dev.rackmount.storage.ItemKey;
import dev.rackmount.world.NetworkManager;
import dev.rackmount.world.Placers;
import dev.rackmount.world.TerminalSession;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.ServerOpListEntry;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.network.payload.AdvancedOpenScreenPayload;

/**
 * Phase 8 acceptance tests (DESIGN.md §15): the permission matrix on a real network, unauthorized
 * BUILD stays disconnected (also through a real placement by a player), the Wireless Terminal and
 * its Access Points, and saving the Security Rack and placers.
 *
 * <p>Layout: Controller, Security Rack, Storage Rack, Terminal in a row going east from (1,1,1).
 */
@GameTestHolder(Rackmount.MOD_ID)
@PrefixGameTestTemplate(false)
public final class SecurityGameTests {

    public static final BlockPos CONTROLLER = new BlockPos(1, 1, 1);
    private static final BlockPos SECURITY = new BlockPos(2, 1, 1);
    private static final BlockPos STORAGE = new BlockPos(3, 1, 1);
    public static final BlockPos TERMINAL = new BlockPos(4, 1, 1);

    private SecurityGameTests() {
    }

    // ---- helpers ---------------------------------------------------------------------------------

    public static void build(GameTestHelper h, boolean secured) {
        h.setBlock(CONTROLLER, RackmountBlocks.CONTROLLER.get());
        h.setBlock(SECURITY, secured ? RackmountBlocks.SECURITY_RACK.get() : RackmountBlocks.LOAD_BANK_RACK.get());
        h.setBlock(STORAGE, RackmountBlocks.STORAGE_RACK.get());
        h.setBlock(TERMINAL, RackmountBlocks.TERMINAL.get());
        RuntimeGameTests.powerEachTick(h, CONTROLLER);
        ((StorageRackBlockEntity) h.getBlockEntity(STORAGE)).slots().setItem(0,
                new ItemStack(RackmountItems.STORAGE_SERVERS.get(0).get()));
    }

    private static NetworkManager manager(GameTestHelper h) {
        return NetworkManager.get(h.getLevel());
    }

    public static SecurityRackBlockEntity security(GameTestHelper h) {
        return h.getBlockEntity(SECURITY);
    }

    public static void ready(GameTestHelper h) {
        h.assertTrue(manager(h).power(h.absolutePos(CONTROLLER)).map(p -> p.online()).orElse(false), "network not online yet");
        h.assertTrue(((StorageRackBlockEntity) h.getBlockEntity(STORAGE)).slotState(0) == ServerSlotState.MOUNTED,
                "server not mounted");
        h.assertBlockProperty(TERMINAL, RackStatus.PROPERTY, RackStatus.ONLINE);
    }

    @SuppressWarnings("removal")
    public static ServerPlayer player(GameTestHelper h) {
        ServerPlayer p = h.makeMockServerPlayerInLevel();
        BlockPos at = h.absolutePos(TERMINAL);
        p.moveTo(at.getX() + 0.5, at.getY() + 1, at.getZ() + 0.5);
        p.getInventory().clearContent();
        MockPlayers.allow(p, List.of(
                AdvancedOpenScreenPayload.TYPE.id(), TerminalContentsPayload.TYPE.id()));
        return p;
    }

    public static void remove(GameTestHelper h, ServerPlayer... players) {
        for (ServerPlayer p : players) {
            p.closeContainer();
            h.getLevel().getServer().getPlayerList().remove(p);
        }
    }

    public static CardHolder holder(ServerPlayer p) {
        return new CardHolder(p.getUUID(), p.getGameProfile().getName());
    }

    private static ItemStack card(ServerPlayer p, Permission... permissions) {
        return AccessCardItem.bound(RackmountItems.ACCESS_CARD.get(), holder(p), Permission.mask(permissions));
    }

    private static ItemKey key(net.minecraft.world.item.Item item) {
        return new ItemKey(item, DataComponentPatch.EMPTY);
    }

    private static void expectMatrix(GameTestHelper h, ServerPlayer p, String who, int expected) {
        for (Permission perm : Permission.values()) {
            boolean want = (expected & perm.bit()) != 0;
            boolean got = manager(h).allows(p, h.absolutePos(TERMINAL), perm);
            if (want != got) {
                throw new GameTestAssertException(who + " " + perm + ": " + got + ", expected " + want);
            }
        }
    }

    // ---- acceptance: permission matrix -----------------------------------------------------------

    /**
     * Owner, a card with VIEW+INSERT, a card with everything but BUILD, no card, an operator without a
     * card, and the same players on an open network. Then the real Terminal paths: denied open,
     * allowed insert, denied extract (nothing moves).
     */
    @GameTest(template = "empty", batch = "security8", timeoutTicks = 400)
    public static void permissionMatrix(GameTestHelper h) {
        build(h, true);
        ServerPlayer owner = player(h);
        ServerPlayer viewer = player(h);
        ServerPlayer admin = player(h);
        ServerPlayer stranger = player(h);
        ServerPlayer op = player(h);
        int all = Permission.ALL;
        int viewInsert = Permission.mask(Permission.VIEW, Permission.INSERT);
        int allButBuild = all & ~Permission.BUILD.bit();
        TerminalSession[] s = new TerminalSession[1];
        StorageGameTests.Probe<Long> probe = new StorageGameTests.Probe<>();
        h.startSequence()
                .thenExecute(() -> {
                    security(h).setOwner(holder(owner));
                    security(h).slots().setItem(0, card(viewer, Permission.VIEW, Permission.INSERT));
                    security(h).slots().setItem(1, card(admin, Permission.VIEW, Permission.INSERT, Permission.EXTRACT,
                            Permission.CRAFT, Permission.CONFIGURE));
                })
                .thenWaitUntil(() -> ready(h))
                .thenExecute(() -> {
                    // GameTestServer gives op() level 0: add a real level-4 operator.
                    h.getLevel().getServer().getPlayerList().getOps().add(new ServerOpListEntry(op.getGameProfile(), 4, false));
                    h.assertTrue(op.hasPermissions(2), "not an operator");
                    try {
                        expectMatrix(h, owner, "owner", all);
                        expectMatrix(h, viewer, "viewer", viewInsert);
                        expectMatrix(h, admin, "admin", allButBuild);
                        expectMatrix(h, stranger, "stranger", 0);
                        expectMatrix(h, op, "operator (opsBypassSecurity off)", 0);
                    } finally {
                        h.getLevel().getServer().getPlayerList().getOps().remove(op.getGameProfile());
                    }
                    // A stranger cannot open the Terminal.
                    h.assertTrue(TerminalBlock.open(stranger, h.getLevel(), h.absolutePos(TERMINAL)).isEmpty(),
                            "a stranger opened the Terminal");
                    // The viewer can, and can insert...
                    s[0] = TerminalBlock.open(viewer, h.getLevel(), h.absolutePos(TERMINAL)).orElseThrow(
                            () -> new GameTestAssertException("the viewer could not open the Terminal"));
                })
                .thenWaitUntil(() -> h.assertTrue(s[0] != null && s[0].status() == RackStatus.ONLINE, "terminal not open and online"))
                .thenExecute(() -> {
                    viewer.containerMenu.setCarried(new ItemStack(Items.DIAMOND, 10));
                    s[0].insertCarried(false);
                })
                .thenWaitUntil(() -> probe.expect(h, CONTROLLER,
                        n -> n.accessibleItems().map(st -> st.available(key(Items.DIAMOND))).orElse(-1L),
                        v -> v == 10, "10 diamonds stored"))
                // ...but not extract: nothing moves.
                .thenExecute(() -> s[0].extract(key(Items.DIAMOND), 10, true))
                .thenIdle(10)
                .thenWaitUntil(() -> probe.expect(h, CONTROLLER,
                        n -> n.accessibleItems().map(st -> st.available(key(Items.DIAMOND))).orElse(-1L),
                        v -> v == 10, "diamonds still stored"))
                .thenExecute(() -> {
                    h.assertTrue(viewer.getInventory().countItem(Items.DIAMOND) == 0, "the viewer extracted without EXTRACT");
                    // Breaking the Security Rack opens the network.
                    h.setBlock(SECURITY, RackmountBlocks.LOAD_BANK_RACK.get());
                })
                .thenWaitUntil(() -> expectMatrix(h, stranger, "stranger on an open network", all))
                .thenExecute(() -> remove(h, owner, viewer, admin, stranger, op))
                .thenSucceed();
    }

    // ---- acceptance: unauthorized BUILD stays disconnected ---------------------------------------

    @GameTest(template = "empty", batch = "security8", timeoutTicks = 400)
    public static void unauthorizedBuildStaysDisconnected(GameTestHelper h) {
        build(h, true);
        ServerPlayer owner = player(h);
        ServerPlayer stranger = player(h);
        BlockPos strangerRack = new BlockPos(5, 1, 1);    // placed by the stranger: stays out
        BlockPos cable = new BlockPos(2, 1, 2);           // the stranger's cable...
        BlockPos beyond = new BlockPos(2, 1, 3);          // ...cuts off the owner's rack behind it
        BlockPos unknown = new BlockPos(3, 2, 1);         // nobody recorded: joins
        BlockPos secondSecurity = new BlockPos(4, 2, 1);  // a second Security Rack: stays out
        h.startSequence()
                .thenExecute(() -> security(h).setOwner(holder(owner)))
                .thenWaitUntil(() -> ready(h))
                .thenExecute(() -> {
                    place(h, strangerRack, RackmountBlocks.LOAD_BANK_RACK.get(), stranger);
                    place(h, cable, RackmountBlocks.CABLES.get(dev.rackmount.core.network.NodeColor.NONE).get(), stranger);
                    place(h, beyond, RackmountBlocks.LOAD_BANK_RACK.get(), owner);
                    h.setBlock(unknown, RackmountBlocks.LOAD_BANK_RACK.get());
                    place(h, secondSecurity, RackmountBlocks.SECURITY_RACK.get(), owner);
                })
                .thenWaitUntil(() -> {
                    h.assertBlockProperty(unknown, RackStatus.PROPERTY, RackStatus.ONLINE);
                    disconnected(h, strangerRack);
                    disconnected(h, cable);
                    h.assertTrue(manager(h).networkAt(h.absolutePos(beyond)).map(n -> n.topology().controllers().isEmpty())
                            .orElse(true), "the rack behind the stranger's cable is still connected");
                    disconnected(h, secondSecurity);
                    h.assertBlockProperty(TERMINAL, RackStatus.PROPERTY, RackStatus.ONLINE); // the rest still works
                })
                // A card with BUILD lets the stranger's blocks join.
                .thenExecute(() -> security(h).slots().setItem(0, card(stranger, Permission.BUILD)))
                .thenWaitUntil(() -> {
                    h.assertBlockProperty(strangerRack, RackStatus.PROPERTY, RackStatus.ONLINE);
                    h.assertBlockProperty(beyond, RackStatus.PROPERTY, RackStatus.ONLINE);
                    h.assertFalse(manager(h).isUnauthorized(h.absolutePos(cable)), "cable still unauthorized");
                    disconnected(h, secondSecurity); // still only one Security Rack per network
                })
                // And taking the card back disconnects them again.
                .thenExecute(() -> security(h).slots().setItem(0, ItemStack.EMPTY))
                .thenWaitUntil(() -> disconnected(h, strangerRack))
                .thenExecute(() -> remove(h, owner, stranger))
                .thenSucceed();
    }

    /** The real path: a player places a rack with the item; the place event records them. */
    @GameTest(template = "empty", batch = "security8", timeoutTicks = 400)
    public static void playerPlacementIsRecorded(GameTestHelper h) {
        build(h, true);
        ServerPlayer owner = player(h);
        ServerPlayer stranger = player(h);
        BlockPos below = STORAGE; // click the top of the Storage Rack
        BlockPos placed = below.above();
        h.startSequence()
                .thenExecute(() -> security(h).setOwner(holder(owner)))
                .thenWaitUntil(() -> ready(h))
                .thenExecute(() -> {
                    stranger.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(RackmountItems.LOAD_BANK_RACK.get()));
                    BlockPos abs = h.absolutePos(below);
                    var result = stranger.getMainHandItem().useOn(new UseOnContext(stranger, InteractionHand.MAIN_HAND,
                            new BlockHitResult(Vec3.atCenterOf(abs).add(0, 0.5, 0), Direction.UP, abs, false)));
                    h.assertTrue(result.consumesAction(), "placement failed: " + result);
                    h.assertBlockPresent(RackmountBlocks.LOAD_BANK_RACK.get(), placed);
                    h.assertTrue(Placers.get(h.getLevel()).placer(h.absolutePos(placed)).equals(Optional.of(stranger.getUUID())),
                            "placer not recorded");
                })
                .thenWaitUntil(() -> disconnected(h, placed))
                .thenExecute(() -> {
                    h.destroyBlock(placed);
                    h.assertTrue(Placers.get(h.getLevel()).placer(h.absolutePos(placed)).isEmpty(), "placer not forgotten");
                    remove(h, owner, stranger);
                })
                .thenSucceed();
    }

    private static void place(GameTestHelper h, BlockPos pos, net.minecraft.world.level.block.Block block, ServerPlayer by) {
        h.setBlock(pos, block);
        manager(h).placedBy(h.absolutePos(pos), by); // as the place event does
    }

    private static void disconnected(GameTestHelper h, BlockPos pos) {
        h.assertTrue(manager(h).isUnauthorized(h.absolutePos(pos)), pos + " is not marked unauthorized");
        h.assertTrue(manager(h).networkAt(h.absolutePos(pos)).isEmpty(), pos + " is in a network");
        if (h.getBlockState(pos).hasProperty(RackStatus.PROPERTY)) {
            h.assertBlockProperty(pos, RackStatus.PROPERTY, RackStatus.OFFLINE);
        }
    }

    // ---- wireless --------------------------------------------------------------------------------

    @GameTest(template = "empty", batch = "security8", timeoutTicks = 400)
    public static void wirelessTerminalNeedsAnAccessPointInRange(GameTestHelper h) {
        build(h, true);
        BlockPos accessPoint = new BlockPos(4, 2, 1);
        ServerPlayer owner = player(h);
        ServerPlayer stranger = player(h);
        ItemStack[] wireless = new ItemStack[1];
        h.startSequence()
                .thenExecute(() -> {
                    security(h).setOwner(holder(owner));
                    wireless[0] = new ItemStack(RackmountItems.WIRELESS_TERMINAL.get());
                })
                .thenWaitUntil(() -> ready(h))
                .thenExecute(() -> {
                    h.assertFalse(WirelessTerminalItem.open(owner, wireless[0]), "opened while not linked");
                    wireless[0].set(RackmountDataComponents.WIRELESS_LINK.get(),
                            GlobalPos.of(h.getLevel().dimension(), h.absolutePos(CONTROLLER)));
                    h.assertFalse(WirelessTerminalItem.open(owner, wireless[0]), "opened without an Access Point");
                    h.setBlock(accessPoint, RackmountBlocks.ACCESS_POINT_RACK.get());
                })
                .thenWaitUntil(() -> h.assertBlockProperty(accessPoint, RackStatus.PROPERTY, RackStatus.ONLINE))
                .thenExecute(() -> {
                    h.assertFalse(WirelessTerminalItem.open(stranger, wireless[0]), "a stranger opened it");
                    h.assertTrue(WirelessTerminalItem.open(owner, wireless[0]), "the owner could not open it in range");
                    h.assertTrue(owner.containerMenu instanceof TerminalMenu, "no Terminal screen");
                    // Walk away: out of range of every Access Point.
                    BlockPos far = h.absolutePos(accessPoint).offset(500, 0, 0);
                    owner.moveTo(far.getX(), far.getY(), far.getZ());
                })
                .thenWaitUntil(() -> h.assertFalse(owner.containerMenu instanceof TerminalMenu, "still open out of range"))
                .thenExecute(() -> {
                    h.assertFalse(WirelessTerminalItem.open(owner, wireless[0]), "opened out of range");
                    remove(h, owner, stranger);
                })
                .thenSucceed();
    }

    /** A linked Wireless Terminal for the test network. */
    public static ItemStack linkedTerminal(GameTestHelper h) {
        ItemStack stack = new ItemStack(RackmountItems.WIRELESS_TERMINAL.get());
        stack.set(RackmountDataComponents.WIRELESS_LINK.get(), GlobalPos.of(h.getLevel().dimension(), h.absolutePos(CONTROLLER)));
        return stack;
    }

    /**
     * Phase 20: the Open Wireless Terminal key opens a carried terminal without holding it (with or
     * without Curios), prefers a linked one over an unlinked one, and says so when there is none;
     * range and permissions are those of a right-click.
     */
    @GameTest(template = "empty", batch = "security8", timeoutTicks = 400)
    public static void wirelessKeyOpensACarriedTerminal(GameTestHelper h) {
        build(h, true);
        BlockPos accessPoint = new BlockPos(4, 2, 1);
        ServerPlayer owner = player(h);
        ServerPlayer stranger = player(h);
        h.startSequence()
                .thenExecute(() -> {
                    security(h).setOwner(holder(owner));
                    h.setBlock(accessPoint, RackmountBlocks.ACCESS_POINT_RACK.get());
                })
                .thenWaitUntil(() -> ready(h))
                .thenWaitUntil(() -> h.assertBlockProperty(accessPoint, RackStatus.PROPERTY, RackStatus.ONLINE))
                .thenExecute(() -> {
                    h.assertTrue(WirelessTerminalItem.find(owner).isEmpty(), "found a terminal in an empty inventory");
                    h.assertFalse(WirelessTerminalItem.openFromKey(owner), "opened with no terminal");
                    // An unlinked one in hand and a linked one deep in the inventory: the linked one opens.
                    owner.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(RackmountItems.WIRELESS_TERMINAL.get()));
                    owner.getInventory().setItem(20, linkedTerminal(h));
                    h.assertTrue(WirelessTerminalItem.find(owner) == owner.getInventory().getItem(20), "did not pick the linked one");
                    h.assertTrue(WirelessTerminalItem.openFromKey(owner), "the key did not open a carried terminal");
                    h.assertTrue(owner.containerMenu instanceof TerminalMenu, "no Terminal screen");
                    stranger.getInventory().setItem(3, linkedTerminal(h));
                    h.assertFalse(WirelessTerminalItem.openFromKey(stranger), "a stranger opened it with the key");
                    h.assertFalse(stranger.containerMenu instanceof TerminalMenu, "stranger got a Terminal screen");
                    remove(h, owner, stranger);
                })
                .thenSucceed();
    }

    // ---- saving ----------------------------------------------------------------------------------

    @GameTest(template = "empty", batch = "security8")
    public static void securityRackAndPlacersAreSaved(GameTestHelper h) {
        h.setBlock(SECURITY, RackmountBlocks.SECURITY_RACK.get());
        SecurityRackBlockEntity rack = security(h);
        UUID a = new UUID(11, 12);
        UUID b = new UUID(13, 14);
        rack.setOwner(new CardHolder(a, "Alice"));
        rack.slots().setItem(5, AccessCardItem.bound(RackmountItems.ACCESS_CARD.get(), new CardHolder(b, "Bob"),
                Permission.mask(Permission.VIEW, Permission.BUILD)));
        var registries = h.getLevel().registryAccess();
        CompoundTag tag = rack.saveWithFullMetadata(registries);
        BlockEntity loaded = BlockEntity.loadStatic(rack.getBlockPos(), rack.getBlockState(), tag, registries);
        if (!(loaded instanceof SecurityRackBlockEntity copy)) {
            throw new GameTestAssertException("did not load");
        }
        h.assertTrue(copy.owner().map(o -> o.id().equals(a) && o.name().equals("Alice")).orElse(false), "owner lost");
        h.assertTrue(copy.policy().allows(b, Permission.BUILD) && copy.policy().allows(b, Permission.VIEW)
                && !copy.policy().allows(b, Permission.EXTRACT), "card permissions lost");

        Placers placers = new Placers();
        placers.set(new BlockPos(1, 2, 3), a);
        placers.set(new BlockPos(-4, 5, -6), b);
        placers.set(new BlockPos(7, 8, 9), Placers.FAKE_PLAYER);
        Placers back = Placers.load(placers.save(new CompoundTag(), registries), registries);
        h.assertTrue(back.size() == 3 && back.placer(new BlockPos(1, 2, 3)).equals(Optional.of(a))
                && back.placer(new BlockPos(-4, 5, -6)).equals(Optional.of(b))
                && back.placer(new BlockPos(7, 8, 9)).equals(Optional.of(Placers.FAKE_PLAYER)), "placers lost");
        h.succeed();
    }

    // ---- a Security Rack rules until it is broken (DESIGN.md §10) ---------------------------------

    private static final UUID OWNER = UUID.fromString("00000000-0000-4000-8000-0000000000a1");
    private static final UUID STRANGER = UUID.fromString("00000000-0000-4000-8000-0000000000b2");

    private static boolean secured(GameTestHelper h) {
        var policy = manager(h).policyAt(h.absolutePos(CONTROLLER));
        return policy.secured() && policy.allows(OWNER, Permission.VIEW) && !policy.allows(STRANGER, Permission.VIEW);
    }

    /**
     * The Security Rack six chunks from the Controller, outside every chunk the test keeps loaded.
     * Once its chunk unloads it is absent from the network (§4), yet the network stays secured and a
     * stranger's block still stays disconnected. Found in the debug pass: the network opened up.
     */
    // Its own batch: the cable leaves the test's area and would cross a neighbouring test's.
    @GameTest(template = "empty", batch = "security_away", timeoutTicks = 1200)
    public static void unloadedSecurityRackStillRules(GameTestHelper h) {
        BlockPos far = new BlockPos(97, 1, 1);
        BlockPos intruder = new BlockPos(1, 2, 1);
        java.util.Set<net.minecraft.world.level.ChunkPos> added = new java.util.LinkedHashSet<>();
        for (int x = 0; x <= far.getX() + 8; x += 8) {
            var c = new net.minecraft.world.level.ChunkPos(h.absolutePos(new BlockPos(Math.min(x, far.getX()), 1, 1)));
            if (h.getLevel().setChunkForced(c.x, c.z, true)) {
                added.add(c); // the test's own chunks are forced by the framework already: leave those
            }
        }
        h.setBlock(CONTROLLER, RackmountBlocks.CONTROLLER.get());
        for (int x = 2; x < far.getX(); x++) {
            h.setBlock(new BlockPos(x, 1, 1), RackmountBlocks.cable(dev.rackmount.core.network.NodeColor.NONE));
        }
        h.setBlock(far, RackmountBlocks.SECURITY_RACK.get());
        ((SecurityRackBlockEntity) h.getBlockEntity(far)).setOwner(new CardHolder(OWNER, "owner"));
        RuntimeGameTests.powerEachTick(h, CONTROLLER);
        BlockPos farAbs = h.absolutePos(far);
        h.startSequence()
                .thenWaitUntil(() -> h.assertTrue(secured(h), "network not secured yet"))
                .thenExecute(() -> added.forEach(c -> h.getLevel().setChunkForced(c.x, c.z, false)))
                // The GameTest server never has spare time in a tick, so the chunk's Unload event (and
                // the rebuild it starts) never comes; the intruder's block starts one instead, which
                // judges the rules again while the rack cannot be read.
                .thenWaitUntil(() -> h.assertFalse(h.getLevel().isLoaded(farAbs), "the Security Rack's chunk is still loaded"))
                .thenExecute(() -> {
                    Placers.get(h.getLevel()).set(h.absolutePos(intruder), STRANGER);
                    h.setBlock(intruder, RackmountBlocks.LOAD_BANK_RACK.get());
                })
                .thenWaitUntil(() -> disconnected(h, intruder))
                .thenExecute(() -> {
                    h.assertTrue(secured(h), "the network opened up while its Security Rack's chunk is unloaded");
                    // The line is outside the test's area, which is all the framework clears.
                    for (int x = 2; x <= far.getX(); x++) {
                        h.setBlock(new BlockPos(x, 1, 1), net.minecraft.world.level.block.Blocks.AIR);
                    }
                })
                .thenSucceed();
    }

    /**
     * Cutting the cable to the Security Rack keeps it ruling (with its current cards); the memory
     * survives a save; breaking the rack opens the network.
     */
    @GameTest(template = "empty", batch = "security8", timeoutTicks = 400)
    public static void securityRackRulesUntilBroken(GameTestHelper h) {
        BlockPos cable = new BlockPos(2, 1, 1);
        BlockPos rack = new BlockPos(3, 1, 1);
        h.setBlock(CONTROLLER, RackmountBlocks.CONTROLLER.get());
        h.setBlock(cable, RackmountBlocks.cable(dev.rackmount.core.network.NodeColor.NONE));
        h.setBlock(rack, RackmountBlocks.SECURITY_RACK.get());
        ((SecurityRackBlockEntity) h.getBlockEntity(rack)).setOwner(new CardHolder(OWNER, "owner"));
        RuntimeGameTests.powerEachTick(h, CONTROLLER);
        h.startSequence()
                .thenWaitUntil(() -> h.assertTrue(secured(h), "network not secured yet"))
                .thenExecute(() -> h.setBlock(cable, net.minecraft.world.level.block.Blocks.AIR))
                .thenWaitUntil(() -> h.assertTrue(manager(h).networkAt(h.absolutePos(CONTROLLER))
                        .map(n -> !n.topology().contains(h.absolutePos(rack))).orElse(false), "rack still connected"))
                .thenExecute(() -> {
                    h.assertTrue(secured(h), "cutting the cable opened the network");
                    // Cards changed on the cut-off rack still apply.
                    ((SecurityRackBlockEntity) h.getBlockEntity(rack)).slots().setItem(0,
                            AccessCardItem.bound(RackmountItems.ACCESS_CARD.get(), new CardHolder(STRANGER, "stranger"),
                                    Permission.mask(Permission.VIEW)));
                })
                .thenWaitUntil(() -> h.assertTrue(manager(h).policyAt(h.absolutePos(CONTROLLER)).allows(STRANGER, Permission.VIEW),
                        "a card added to the cut-off rack does not apply"))
                .thenExecute(() -> {
                    var registries = h.getLevel().registryAccess();
                    var memory = dev.rackmount.world.SecurityMemory.get(h.getLevel());
                    var loaded = dev.rackmount.world.SecurityMemory.load(memory.save(new CompoundTag(), registries), registries);
                    h.assertTrue(loaded.get(h.absolutePos(CONTROLLER)).equals(memory.get(h.absolutePos(CONTROLLER)))
                            && loaded.get(h.absolutePos(CONTROLLER)).isPresent(), "memory not saved exactly");
                    h.setBlock(rack, net.minecraft.world.level.block.Blocks.AIR);
                })
                .thenWaitUntil(() -> h.assertFalse(manager(h).policyAt(h.absolutePos(CONTROLLER)).secured(),
                        "still secured after the Security Rack was broken"))
                .thenExecute(() -> h.assertTrue(dev.rackmount.world.SecurityMemory.get(h.getLevel())
                        .get(h.absolutePos(CONTROLLER)).isEmpty(), "the broken rack is still remembered"))
                .thenSucceed();
    }
}
