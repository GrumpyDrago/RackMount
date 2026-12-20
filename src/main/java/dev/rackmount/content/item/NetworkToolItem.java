package dev.rackmount.content.item;

import dev.rackmount.content.RackMessages;
import dev.rackmount.content.RackmountDataComponents;
import dev.rackmount.content.block.ControllerBlock;
import dev.rackmount.content.block.NetworkBlock;
import dev.rackmount.content.block.SwitchRackBlock;
import dev.rackmount.content.blockentity.MachineRackBlockEntity;
import dev.rackmount.content.blockentity.RackBlockEntity;
import dev.rackmount.content.blockentity.UpsRackBlockEntity;
import dev.rackmount.world.GroupEditor;
import dev.rackmount.world.NetworkKey;
import dev.rackmount.world.NetworkManager;
import java.util.List;
import java.util.Optional;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Configures racks (DESIGN.md §6.4) and links Machine Racks into groups (§7.5). Sneak-right-click
 * in the air switches mode.
 *
 * <ul>
 * <li><b>Settings:</b> right-click a rack: next priority (0-9, wrapping); sneak-right-click: toggle
 * Critical. On a Controller: network power report.</li>
 * <li><b>Link:</b> right-click a Machine Rack to pick it, then another to link them: the second
 * joins the first one's group (a new group if it has none: Parallel for the same server type, a
 * Chain otherwise), and becomes the next pick so a chain is built rack by rack. Right-click the
 * picked rack again to drop the pick. Sneak-right-click a rack: take it out of its group.</li>
 * </ul>
 * Runs before any block interaction ({@code onItemUseFirst}), so it behaves the same on every block.
 */
public final class NetworkToolItem extends Item {

    public static final int MODE_SETTINGS = 0;
    public static final int MODE_LINK = 1;

    public NetworkToolItem(Properties properties) {
        super(properties);
    }

    public static int mode(ItemStack stack) {
        return stack.getOrDefault(RackmountDataComponents.TOOL_MODE.get(), MODE_SETTINGS);
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (!player.isSecondaryUseActive()) {
            return InteractionResultHolder.pass(stack);
        }
        if (!level.isClientSide) {
            int next = mode(stack) == MODE_LINK ? MODE_SETTINGS : MODE_LINK;
            stack.set(RackmountDataComponents.TOOL_MODE.get(), next);
            stack.remove(RackmountDataComponents.LINK_FROM.get());
            player.displayClientMessage(Component.translatable("message.rackmount.tool.mode." + modeName(next)), true);
        }
        return InteractionResultHolder.sidedSuccess(stack, level.isClientSide);
    }

    private static String modeName(int mode) {
        return mode == MODE_LINK ? "link" : "settings";
    }

    @Override
    public InteractionResult onItemUseFirst(ItemStack stack, UseOnContext context) {
        BlockState state = context.getLevel().getBlockState(context.getClickedPos());
        if (!(state.getBlock() instanceof NetworkBlock)) {
            return InteractionResult.PASS;
        }
        Player player = context.getPlayer();
        if (!(context.getLevel() instanceof ServerLevel level) || player == null) {
            return InteractionResult.SUCCESS;
        }
        BlockPos pos = context.getClickedPos();
        // Reading a Controller's power needs VIEW; everything else changes settings.
        dev.rackmount.core.security.Permission needed = mode(stack) != MODE_LINK && state.getBlock() instanceof ControllerBlock
                ? dev.rackmount.core.security.Permission.VIEW : dev.rackmount.core.security.Permission.CONFIGURE;
        if (player instanceof net.minecraft.server.level.ServerPlayer sp && NetworkManager.get(level).denied(sp, pos, needed)) {
            return InteractionResult.CONSUME;
        }
        if (mode(stack) == MODE_LINK) {
            link(stack, level, player, pos);
            return InteractionResult.CONSUME;
        }
        if (level.getBlockEntity(pos) instanceof RackBlockEntity rack) {
            if (player.isSecondaryUseActive()) {
                rack.setCritical(!rack.critical());
            } else {
                rack.setPriority(rack.priority() >= RackBlockEntity.MAX_PRIORITY
                        ? RackBlockEntity.MIN_PRIORITY : rack.priority() + 1);
            }
            player.displayClientMessage(Component.translatable("message.rackmount.rack.settings",
                    rack.priority(), RackMessages.onOff(rack.critical())), true);
        } else if (state.getBlock() instanceof ControllerBlock) {
            RackMessages.power(player, NetworkManager.get(level), pos);
        } else if (state.getBlock() instanceof SwitchRackBlock) {
            player.displayClientMessage(Component.translatable("message.rackmount.switch.critical"), true);
        } else if (level.getBlockEntity(pos) instanceof UpsRackBlockEntity ups) {
            RackMessages.upsInfo(player, ups);
        } else {
            player.displayClientMessage(Component.translatable("message.rackmount.tool.no_settings"), true);
        }
        return InteractionResult.CONSUME;
    }

    private static void link(ItemStack stack, ServerLevel level, Player player, BlockPos pos) {
        if (!(level.getBlockEntity(pos) instanceof MachineRackBlockEntity)) {
            player.displayClientMessage(Component.translatable("message.rackmount.tool.link.not_machine"), true);
            return;
        }
        Optional<NetworkKey> key = NetworkManager.get(level).keyAt(pos);
        if (key.isEmpty()) {
            player.displayClientMessage(Component.translatable("message.rackmount.group.not_member"), true);
            return;
        }
        GroupEditor editor = new GroupEditor(level, key.get());
        if (player.isSecondaryUseActive()) {
            editor.removeMember(pos);
            stack.remove(RackmountDataComponents.LINK_FROM.get());
            player.displayClientMessage(Component.translatable("message.rackmount.tool.link.removed"), true);
            return;
        }
        GlobalPos from = stack.get(RackmountDataComponents.LINK_FROM.get());
        GlobalPos here = GlobalPos.of(level.dimension(), pos.immutable());
        if (from == null || !from.dimension().equals(level.dimension()) || !editor.isMember(from.pos())) {
            stack.set(RackmountDataComponents.LINK_FROM.get(), here);
            player.displayClientMessage(Component.translatable("message.rackmount.tool.link.picked",
                    pos.getX(), pos.getY(), pos.getZ()), true);
            return;
        }
        if (from.pos().equals(pos)) {
            stack.remove(RackmountDataComponents.LINK_FROM.get());
            player.displayClientMessage(Component.translatable("message.rackmount.tool.link.cleared"), true);
            return;
        }
        Optional<Component> error = editor.link(from.pos(), pos);
        if (error.isPresent()) {
            player.displayClientMessage(error.get().copy().withStyle(ChatFormatting.RED), true);
            return;
        }
        stack.set(RackmountDataComponents.LINK_FROM.get(), here); // next link starts here
        player.displayClientMessage(Component.translatable("message.rackmount.tool.link.linked",
                from.pos().getX(), from.pos().getY(), from.pos().getZ(), pos.getX(), pos.getY(), pos.getZ()), true);
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> tooltip, TooltipFlag flag) {
        tooltip.add(Component.translatable("tooltip.rackmount.tool.mode",
                Component.translatable("tooltip.rackmount.tool.mode." + modeName(mode(stack)))).withStyle(ChatFormatting.GRAY));
        tooltip.add(Component.translatable("tooltip.rackmount.tool.switch").withStyle(ChatFormatting.DARK_GRAY));
    }
}
