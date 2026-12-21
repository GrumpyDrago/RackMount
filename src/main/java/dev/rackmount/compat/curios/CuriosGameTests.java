package dev.rackmount.compat.curios;

import dev.rackmount.content.RackmountBlocks;
import dev.rackmount.content.RackmountItems;
import dev.rackmount.content.block.RackStatus;
import dev.rackmount.content.item.WirelessTerminalItem;
import dev.rackmount.content.menu.TerminalMenu;
import dev.rackmount.gametest.SecurityGameTests;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import top.theillusivec4.curios.api.CuriosApi;
import top.theillusivec4.curios.api.SlotContext;
import top.theillusivec4.curios.api.type.inventory.ICurioStacksHandler;

/**
 * Phase 20 acceptance tests (DESIGN.md §15): every player has the Rackmount Curios slot, it takes
 * only Wireless Terminals, and the Open Wireless Terminal key opens the worn one with the usual
 * range and permission checks. Registered by {@link CuriosCompat} only when Curios is present.
 */
@PrefixGameTestTemplate(false)
public final class CuriosGameTests {

    private static final String NS = "rackmount";
    private static final BlockPos ACCESS_POINT = new BlockPos(4, 2, 1);

    private CuriosGameTests() {
    }

    private static ICurioStacksHandler slot(GameTestHelper h, ServerPlayer player) {
        return CuriosApi.getCuriosInventory(player).flatMap(inv -> inv.getStacksHandler(CuriosCompat.SLOT))
                .orElseThrow(() -> new net.minecraft.gametest.framework.GameTestAssertException(
                        "the player has no " + CuriosCompat.SLOT + " Curios slot"));
    }

    private static boolean valid(ServerPlayer player, ItemStack stack) {
        return CuriosApi.isStackValid(new SlotContext(CuriosCompat.SLOT, player, 0, false, true), stack);
    }

    @GameTest(templateNamespace = NS, template = "empty", batch = "curios20")
    public static void slotHoldsOnlyWirelessTerminals(GameTestHelper h) {
        ServerPlayer player = SecurityGameTests.player(h);
        ICurioStacksHandler handler = slot(h, player);
        h.assertTrue(handler.getSlots() == 1, "slot count " + handler.getSlots() + ", expected 1");
        h.assertTrue(valid(player, new ItemStack(RackmountItems.WIRELESS_TERMINAL.get())), "a Wireless Terminal is refused");
        h.assertTrue(valid(player, SecurityGameTests.linkedTerminal(h)), "a linked Wireless Terminal is refused");
        for (ItemStack other : new ItemStack[] {new ItemStack(Items.APPLE), new ItemStack(Items.TOTEM_OF_UNDYING),
                new ItemStack(RackmountItems.ACCESS_CARD.get()), new ItemStack(RackmountBlocks.TERMINAL.get())}) {
            h.assertFalse(valid(player, other), other.getItem() + " fits the Wireless Terminal slot");
        }
        // The terminal fits no other Curios slot (it is no generic curio).
        for (String id : CuriosApi.getPlayerSlots(player).keySet()) {
            if (!id.equals(CuriosCompat.SLOT)) {
                h.assertFalse(CuriosApi.isStackValid(new SlotContext(id, player, 0, false, true),
                        new ItemStack(RackmountItems.WIRELESS_TERMINAL.get())), "a Wireless Terminal fits the " + id + " slot");
            }
        }
        SecurityGameTests.remove(h, player);
        h.succeed();
    }

    @GameTest(templateNamespace = NS, template = "empty", batch = "curios20", timeoutTicks = 400)
    public static void keyOpensTheWornTerminal(GameTestHelper h) {
        SecurityGameTests.build(h, true);
        ServerPlayer owner = SecurityGameTests.player(h);
        ServerPlayer stranger = SecurityGameTests.player(h);
        h.startSequence()
                .thenExecute(() -> {
                    SecurityGameTests.security(h).setOwner(SecurityGameTests.holder(owner));
                    h.setBlock(ACCESS_POINT, RackmountBlocks.ACCESS_POINT_RACK.get());
                })
                .thenWaitUntil(() -> SecurityGameTests.ready(h))
                .thenWaitUntil(() -> h.assertBlockProperty(ACCESS_POINT, RackStatus.PROPERTY, RackStatus.ONLINE))
                .thenExecute(() -> {
                    ItemStack worn = SecurityGameTests.linkedTerminal(h);
                    slot(h, owner).getStacks().setStackInSlot(0, worn);
                    h.assertTrue(owner.getInventory().isEmpty(), "the owner carries something");
                    h.assertTrue(WirelessTerminalItem.find(owner) == worn, "the worn terminal is not the one the key picks");
                    // Worn beats carried: a carried linked terminal is not the one picked.
                    owner.getInventory().setItem(4, SecurityGameTests.linkedTerminal(h));
                    h.assertTrue(WirelessTerminalItem.find(owner) == worn, "a carried terminal won over the worn one");
                    owner.getInventory().clearContent();
                    h.assertTrue(WirelessTerminalItem.openFromKey(owner), "the key did not open the worn terminal");
                    h.assertTrue(owner.containerMenu instanceof TerminalMenu, "no Terminal screen");
                    slot(h, stranger).getStacks().setStackInSlot(0, SecurityGameTests.linkedTerminal(h));
                    h.assertFalse(WirelessTerminalItem.openFromKey(stranger), "a stranger opened a worn terminal");
                    // Walk away: the worn terminal's session ends out of range like a held one.
                    BlockPos far = h.absolutePos(ACCESS_POINT).offset(500, 0, 0);
                    owner.moveTo(far.getX(), far.getY(), far.getZ());
                })
                .thenWaitUntil(() -> h.assertFalse(owner.containerMenu instanceof TerminalMenu, "still open out of range"))
                .thenExecute(() -> {
                    h.assertFalse(WirelessTerminalItem.openFromKey(owner), "opened out of range");
                    SecurityGameTests.remove(h, owner, stranger);
                })
                .thenSucceed();
    }
}
