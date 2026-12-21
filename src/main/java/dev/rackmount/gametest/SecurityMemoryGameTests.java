package dev.rackmount.gametest;

import dev.rackmount.Rackmount;
import dev.rackmount.content.RackmountBlocks;
import dev.rackmount.content.RackmountItems;
import dev.rackmount.content.blockentity.SecurityRackBlockEntity;
import dev.rackmount.content.item.AccessCardItem;
import dev.rackmount.core.network.NodeColor;
import dev.rackmount.core.security.Permission;
import dev.rackmount.security.CardHolder;
import dev.rackmount.world.NetworkManager;
import dev.rackmount.world.Placers;
import dev.rackmount.world.SecurityMemory;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * Remembered Security Rack rules (DESIGN.md §10), from the debug pass after Phase 24: networks that
 * touched keep their own racks, and a cut-off rack's changes and removal reach its networks at once.
 */
@GameTestHolder(Rackmount.MOD_ID)
@PrefixGameTestTemplate(false)
public final class SecurityMemoryGameTests {

    private static final UUID A = UUID.fromString("00000000-0000-4000-8000-00000000000a");
    private static final UUID B = UUID.fromString("00000000-0000-4000-8000-00000000000b");
    private static final BlockPos CONTROLLER_A = new BlockPos(1, 1, 1);
    private static final BlockPos RACK_A = new BlockPos(2, 1, 1);
    private static final BlockPos CONTROLLER_B = new BlockPos(1, 1, 5);
    private static final BlockPos RACK_B = new BlockPos(2, 1, 5);
    private static final BlockPos BRIDGE = new BlockPos(1, 1, 3);

    private SecurityMemoryGameTests() {
    }

    private static NetworkManager manager(GameTestHelper h) {
        return NetworkManager.get(h.getLevel());
    }

    private static boolean ruledBy(GameTestHelper h, BlockPos controller, UUID owner) {
        var p = manager(h).policyAt(h.absolutePos(controller));
        return p.secured() && p.owner().map(owner::equals).orElse(false);
    }

    private static void secure(GameTestHelper h, BlockPos rack, UUID owner) {
        h.setBlock(rack, RackmountBlocks.SECURITY_RACK.get());
        ((SecurityRackBlockEntity) h.getBlockEntity(rack)).setOwner(new CardHolder(owner, owner.toString()));
    }

    private static ItemStack card(UUID who, Permission... permissions) {
        return AccessCardItem.bound(RackmountItems.ACCESS_CARD.get(), new CardHolder(who, "player"), Permission.mask(permissions));
    }

    /**
     * Two secured networks joined for a moment by a cable, then apart again: each is ruled by its own
     * Security Rack. Found in the debug pass: the older rack went on ruling the other network too, and
     * its own rack stayed disconnected.
     */
    @GameTest(template = "empty", batch = "security_memory", timeoutTicks = 400)
    public static void touchingNetworksKeepTheirOwnRacks(GameTestHelper h) {
        h.setBlock(CONTROLLER_A, RackmountBlocks.CONTROLLER.get());
        h.setBlock(CONTROLLER_B, RackmountBlocks.CONTROLLER.get());
        h.setBlock(new BlockPos(1, 1, 2), RackmountBlocks.cable(NodeColor.NONE));
        h.setBlock(new BlockPos(1, 1, 4), RackmountBlocks.cable(NodeColor.NONE));
        secure(h, RACK_A, A);
        RuntimeGameTests.powerEachTick(h, CONTROLLER_A);
        RuntimeGameTests.powerEachTick(h, CONTROLLER_B);
        h.startSequence()
                .thenIdle(3) // B's rack is the younger one
                .thenExecute(() -> secure(h, RACK_B, B))
                .thenWaitUntil(() -> h.assertTrue(ruledBy(h, CONTROLLER_A, A) && ruledBy(h, CONTROLLER_B, B), "not secured yet"))
                .thenExecute(() -> h.setBlock(BRIDGE, RackmountBlocks.cable(NodeColor.NONE)))
                .thenWaitUntil(() -> h.assertTrue(manager(h).networkAt(h.absolutePos(CONTROLLER_A))
                        .map(n -> n.topology().contains(h.absolutePos(CONTROLLER_B))).orElse(false), "not joined yet"))
                .thenIdle(5)
                .thenExecute(() -> h.setBlock(BRIDGE, Blocks.AIR))
                .thenWaitUntil(() -> h.assertTrue(manager(h).networkAt(h.absolutePos(CONTROLLER_B))
                        .map(n -> !n.topology().contains(h.absolutePos(CONTROLLER_A))).orElse(false), "still joined"))
                .thenWaitUntil(() -> h.assertTrue(ruledBy(h, CONTROLLER_B, B), "network B is ruled by " + manager(h)
                        .policyAt(h.absolutePos(CONTROLLER_B)).owner()))
                .thenExecute(() -> {
                    h.assertTrue(ruledBy(h, CONTROLLER_A, A), "network A lost its rack");
                    h.assertTrue(!manager(h).isUnauthorized(h.absolutePos(RACK_B)), "network B's own rack is left out");
                    h.assertTrue(SecurityMemory.get(h.getLevel()).get(h.absolutePos(CONTROLLER_B)).map(e -> e.rack()
                            .equals(h.absolutePos(RACK_B))).orElse(false), "B remembers another rack");
                })
                .thenSucceed();
    }

    /**
     * A cut-off Security Rack: a card change reaches the remembered rules at once (no one has to ask
     * for them first, so a revoked card never comes back from an old memory) and judges BUILD again;
     * breaking the rack forgets it at once.
     */
    @GameTest(template = "empty", batch = "security_memory", timeoutTicks = 400)
    public static void cutOffRackChangesReachItsNetwork(GameTestHelper h) {
        BlockPos cable = new BlockPos(2, 1, 1);
        BlockPos rack = new BlockPos(3, 1, 1);
        BlockPos intruder = new BlockPos(1, 2, 1);
        h.setBlock(CONTROLLER_A, RackmountBlocks.CONTROLLER.get());
        h.setBlock(cable, RackmountBlocks.cable(NodeColor.NONE));
        secure(h, rack, A);
        RuntimeGameTests.powerEachTick(h, CONTROLLER_A);
        SecurityMemory memory = SecurityMemory.get(h.getLevel());
        BlockPos controller = h.absolutePos(CONTROLLER_A);
        h.startSequence()
                .thenWaitUntil(() -> h.assertTrue(ruledBy(h, CONTROLLER_A, A), "not secured yet"))
                .thenExecute(() -> {
                    h.setBlock(cable, Blocks.AIR);
                    Placers.get(h.getLevel()).set(h.absolutePos(intruder), B);
                    h.setBlock(intruder, RackmountBlocks.LOAD_BANK_RACK.get());
                })
                .thenWaitUntil(() -> SecurityGameTests.disconnected(h, intruder))
                .thenExecute(() -> {
                    SecurityRackBlockEntity r = h.getBlockEntity(rack);
                    r.slots().setItem(0, card(B, Permission.VIEW, Permission.BUILD));
                    h.assertTrue(memory.get(controller).map(e -> e.policy().allows(B, Permission.BUILD)).orElse(false),
                            "the remembered rules miss the new card");
                })
                .thenWaitUntil(() -> h.assertTrue(!manager(h).isUnauthorized(h.absolutePos(intruder)),
                        "a BUILD card on the cut-off rack did not reconnect B's block"))
                .thenExecute(() -> {
                    ((SecurityRackBlockEntity) h.getBlockEntity(rack)).slots().removeItemNoUpdate(0);
                    h.assertTrue(memory.get(controller).map(e -> !e.policy().allows(B, Permission.VIEW)).orElse(false),
                            "a revoked card is still remembered");
                })
                .thenWaitUntil(() -> SecurityGameTests.disconnected(h, intruder))
                .thenExecute(() -> {
                    h.setBlock(rack, Blocks.AIR);
                    h.assertTrue(memory.get(controller).isEmpty(), "the broken rack is still remembered");
                })
                .thenWaitUntil(() -> h.assertTrue(!manager(h).isUnauthorized(h.absolutePos(intruder)),
                        "B's block stayed out after the Security Rack was broken"))
                .thenSucceed();
    }
}
