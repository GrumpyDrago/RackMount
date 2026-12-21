package dev.rackmount.compat.curios;

import dev.rackmount.Rackmount;
import dev.rackmount.content.item.WirelessTerminalItem;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
import net.neoforged.neoforge.event.RegisterGameTestsEvent;
import top.theillusivec4.curios.api.CuriosApi;
import top.theillusivec4.curios.api.type.inventory.IDynamicStackHandler;

/**
 * Curios compat (Phase 20, CLAUDE.md rule 7). Only class-loaded when Curios is present:
 * {@link Rackmount} calls {@link #init} behind a {@code ModList} check, and nothing else names a
 * class of this package.
 *
 * <p>Players get a {@value #SLOT} slot (data: {@code data/rackmount/curios/slots} and
 * {@code curios/entities}) whose only validator, {@link #VALIDATOR}, accepts Wireless Terminals and
 * nothing else. A worn terminal is what the Open Wireless Terminal key opens first.
 */
public final class CuriosCompat {

    public static final String MOD_ID = "curios";
    /** The Curios slot id (Curios slot ids are global, hence the prefix). */
    public static final String SLOT = "rackmount_wireless_terminal";
    public static final ResourceLocation VALIDATOR =
            ResourceLocation.fromNamespaceAndPath(Rackmount.MOD_ID, "wireless_terminal");

    private CuriosCompat() {
    }

    public static void init(IEventBus modBus) {
        modBus.addListener(CuriosCompat::setup);
        modBus.addListener((RegisterGameTestsEvent event) -> event.register(CuriosGameTests.class));
    }

    private static void setup(FMLCommonSetupEvent event) {
        CuriosApi.registerCurioPredicate(VALIDATOR, result -> isTerminal(result.stack()));
        WirelessTerminalItem.addWornSource(CuriosCompat::worn);
    }

    static boolean isTerminal(ItemStack stack) {
        return stack.getItem() instanceof WirelessTerminalItem;
    }

    /** The Wireless Terminal in the player's Rackmount slot (a linked one first), or empty. */
    static ItemStack worn(Player player) {
        return CuriosApi.getCuriosInventory(player)
                .flatMap(inventory -> inventory.getStacksHandler(SLOT))
                .map(handler -> {
                    IDynamicStackHandler stacks = handler.getStacks();
                    ItemStack first = ItemStack.EMPTY;
                    for (int i = 0; i < stacks.getSlots(); i++) {
                        ItemStack stack = stacks.getStackInSlot(i);
                        if (isTerminal(stack)) {
                            if (stack.has(dev.rackmount.content.RackmountDataComponents.WIRELESS_LINK.get())) {
                                return stack;
                            }
                            if (first.isEmpty()) {
                                first = stack;
                            }
                        }
                    }
                    return first;
                })
                .orElse(ItemStack.EMPTY);
    }
}
