package dev.rackmount.content.item;

import dev.rackmount.content.RackmountDataComponents;
import dev.rackmount.content.block.ControllerBlock;
import dev.rackmount.content.block.TerminalBlock;
import dev.rackmount.world.NetworkManager;
import java.util.List;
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
 */
public final class WirelessTerminalItem extends Item {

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

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> tooltip, TooltipFlag flag) {
        GlobalPos link = stack.get(RackmountDataComponents.WIRELESS_LINK.get());
        tooltip.add((link == null
                ? Component.translatable("tooltip.rackmount.wireless.unlinked")
                : Component.translatable("tooltip.rackmount.wireless.linked", link.pos().getX(), link.pos().getY(),
                        link.pos().getZ(), link.dimension().location().toString())).withStyle(ChatFormatting.GRAY));
    }
}
