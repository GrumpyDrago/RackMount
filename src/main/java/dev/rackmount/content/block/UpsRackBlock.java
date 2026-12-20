package dev.rackmount.content.block;

import dev.rackmount.content.RackMessages;
import dev.rackmount.content.blockentity.UpsRackBlockEntity;
import dev.rackmount.content.item.BatteryModuleItem;
import dev.rackmount.core.network.NodeKind;
import dev.rackmount.world.NetworkManager;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.ItemInteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;

/**
 * Holds Battery Modules that add capacity to the network pool (DESIGN.md §6.2). Uses no ports and
 * draws nothing. Right-click with a module to install it; sneak-right-click with an empty hand to
 * take the last one out. Does not tick.
 */
public final class UpsRackBlock extends Block implements EntityBlock, NetworkBlock {

    public UpsRackBlock(Properties properties) {
        super(properties);
    }

    @Override
    public NodeKind nodeKind() {
        return NodeKind.RACK;
    }

    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new UpsRackBlockEntity(pos, state);
    }

    @Override
    protected ItemInteractionResult useItemOn(ItemStack stack, BlockState state, Level level, BlockPos pos, Player player,
                                              InteractionHand hand, BlockHitResult hit) {
        if (!(stack.getItem() instanceof BatteryModuleItem)) {
            return ItemInteractionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION;
        }
        if (level instanceof ServerLevel serverLevel && level.getBlockEntity(pos) instanceof UpsRackBlockEntity ups) {
            if (player instanceof net.minecraft.server.level.ServerPlayer sp
                    && NetworkManager.get(serverLevel).denied(sp, pos, dev.rackmount.core.security.Permission.CONFIGURE)) {
                return ItemInteractionResult.CONSUME;
            }
            if (ups.insert(stack)) {
                stack.consume(1, player);
                NetworkManager.get(serverLevel).markPowerDirty(pos);
                RackMessages.upsInfo(player, ups);
            } else {
                player.displayClientMessage(Component.translatable("message.rackmount.ups.full"), true);
            }
        }
        return ItemInteractionResult.sidedSuccess(level.isClientSide);
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
        if (level instanceof ServerLevel serverLevel && level.getBlockEntity(pos) instanceof UpsRackBlockEntity ups) {
            if (player.isShiftKeyDown() && !(player instanceof net.minecraft.server.level.ServerPlayer sp
                    && NetworkManager.get(serverLevel).denied(sp, pos, dev.rackmount.core.security.Permission.CONFIGURE))) {
                ItemStack removed = ups.removeLast();
                if (!removed.isEmpty()) {
                    NetworkManager.get(serverLevel).capacityRemoved(pos, UpsRackBlockEntity.capacityOf(removed));
                    player.getInventory().placeItemBackInInventory(removed);
                }
            }
            RackMessages.upsInfo(player, ups);
        }
        return InteractionResult.sidedSuccess(level.isClientSide);
    }

    @Override
    protected void onPlace(BlockState state, Level level, BlockPos pos, BlockState oldState, boolean movedByPiston) {
        super.onPlace(state, level, pos, oldState, movedByPiston);
        NetworkBlocks.placed(state, level, pos, oldState);
    }

    @Override
    protected void onRemove(BlockState state, Level level, BlockPos pos, BlockState newState, boolean movedByPiston) {
        if (!state.is(newState.getBlock()) && level instanceof ServerLevel serverLevel
                && level.getBlockEntity(pos) instanceof UpsRackBlockEntity ups) {
            long capacity = ups.capacity();
            for (ItemStack module : ups.removeAll()) {
                Block.popResource(level, pos, module);
            }
            NetworkManager.get(serverLevel).capacityRemoved(pos, capacity);
        }
        NetworkBlocks.removed(state, level, pos, newState);
        super.onRemove(state, level, pos, newState, movedByPiston);
    }
}