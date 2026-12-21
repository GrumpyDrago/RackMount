package dev.rackmount.content.item;

import dev.rackmount.content.RackmountDataComponents;
import dev.rackmount.content.block.ControllerBlock;
import dev.rackmount.content.block.TerminalBlock;
import dev.rackmount.world.NetworkManager;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import net.minecraft.ChatFormatting;
import net.minecraft.core.GlobalPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;

/**
 * Wireless Terminal (DESIGN.md §3.2): sneak-right-click a Controller to link it; right-click to open
 * that network's Terminal while within range of one of its powered Access Point Racks (same
 * dimension). Needs VIEW on a secured network; moving items needs INSERT / EXTRACT as usual.
 *
 * <p>The Open Wireless Terminal key ({@link #openFromKey}) opens one without holding it: a worn one
 * first (the Curios slot, Phase 20, through {@link #addWornSource}), then hands, then inventory.
 */
public final class WirelessTerminalItem extends Item {

    /** Places a player can wear a Wireless Terminal, added by compat (Curios); empty stack if none. */
    private static final List<Function<Player, ItemStack>> WORN = new CopyOnWriteArrayList<>();

    public WirelessTerminalItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResult useOn(UseOnContext context) {
        Player player = context.getPlayer();
        if (player == null || !player.isSecondaryUseActive()
                || !(context.getLevel().getBlockState(context.getClickedPos()).getBlock() instanceof ControllerBlock)) {
            return InteractionResult.PASS;
        }
        if (!context.getLevel().isClientSide) {
            context.getItemInHand().set(RackmountDataComponents.WIRELESS_LINK.get(),
                    GlobalPos.of(context.getLevel().dimension(), context.getClickedPos().immutable()));
            player.displayClientMessage(Component.translatable("message.rackmount.wireless.linked"), true);
        }
        return InteractionResult.sidedSuccess(context.getLevel().isClientSide);
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (!(player instanceof ServerPlayer sp) || !(level instanceof ServerLevel)) {
            return InteractionResultHolder.sidedSuccess(stack, level.isClientSide);
        }
        open(sp, stack);
        return InteractionResultHolder.consume(stack);
    }

    /** Opens the linked network's Terminal if possible; tells the player why not otherwise. */
    public static boolean open(ServerPlayer player, ItemStack stack) {
        GlobalPos link = stack.get(RackmountDataComponents.WIRELESS_LINK.get());
        if (link == null) {
            player.displayClientMessage(Component.translatable("message.rackmount.wireless.not_linked"), true);
            return false;
        }
        ServerLevel level = player.serverLevel();
        if (!level.dimension().equals(link.dimension())) {
            player.displayClientMessage(Component.translatable("message.rackmount.wireless.out_of_range"), true);
            return false;
        }
        return NetworkManager.get(level).openWireless(player, link.pos())
                .flatMap(s -> TerminalBlock.openMenu(player, level, s.terminal(), s)).isPresent();
    }

    /** Adds a place a player can wear a Wireless Terminal (compat only). */
    public static void addWornSource(Function<Player, ItemStack> source) {
        WORN.add(source);
    }

    /**
     * The Wireless Terminal the key opens: worn ones, then main hand, off hand, then inventory. A
     * linked one wins over an unlinked one; otherwise the first found. Empty if the player has none.
     */
    public static ItemStack find(Player player) {
        List<ItemStack> candidates = new ArrayList<>();
        for (Function<Player, ItemStack> source : WORN) {
            candidates.add(source.apply(player));
        }
        candidates.add(player.getMainHandItem());
        candidates.add(player.getOffhandItem());
        candidates.addAll(player.getInventory().items);
        ItemStack first = ItemStack.EMPTY;
        for (ItemStack stack : candidates) {
            if (stack.getItem() instanceof WirelessTerminalItem) {
                if (stack.has(RackmountDataComponents.WIRELESS_LINK.get())) {
                    return stack;
                }
                if (first.isEmpty()) {
                    first = stack;
                }
            }
        }
        return first;
    }

    /** The Open Wireless Terminal key: opens {@link #find}'s terminal, or says there is none. */
    public static boolean openFromKey(ServerPlayer player) {
        ItemStack stack = find(player);
        if (stack.isEmpty()) {
            player.displayClientMessage(Component.translatable("message.rackmount.wireless.none"), true);
            return false;
        }
        return open(player, stack);
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> tooltip, TooltipFlag flag) {
        GlobalPos link = stack.get(RackmountDataComponents.WIRELESS_LINK.get());
        tooltip.add((link == null
                ? Component.translatable("tooltip.rackmount.wireless.unlinked")
                : Component.translatable("tooltip.rackmount.wireless.linked", link.pos().getX(), link.pos().getY(),
                        link.pos().getZ(), link.dimension().location().toString())).withStyle(ChatFormatting.GRAY));
    }
}
