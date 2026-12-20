package dev.rackmount.content.item;

import dev.rackmount.content.RackMessages;
import dev.rackmount.content.block.ControllerBlock;
import dev.rackmount.content.block.NetworkBlock;
import dev.rackmount.content.block.SwitchRackBlock;
import dev.rackmount.content.blockentity.RackBlockEntity;
import dev.rackmount.content.blockentity.UpsRackBlockEntity;
import dev.rackmount.world.NetworkManager;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Configures racks until rack screens exist (DESIGN.md §6.4). Right-click a rack: next priority
 * (0-9, wrapping). Sneak-right-click: toggle Critical. On a Controller: network power report.
 * Runs before any block interaction ({@code onItemUseFirst}), so it behaves the same on every block.
 */
public final class NetworkToolItem extends Item {

    public NetworkToolItem(Properties properties) {
        super(properties);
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
}