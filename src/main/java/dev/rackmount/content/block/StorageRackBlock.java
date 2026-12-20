package dev.rackmount.content.block;

import dev.rackmount.content.blockentity.StorageRackBlockEntity;
import dev.rackmount.content.menu.StorageRackMenu;
import dev.rackmount.core.network.NodeKind;
import dev.rackmount.world.NetworkManager;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.phys.BlockHitResult;

/**
 * Holds up to 8 Storage Servers (DESIGN.md §3.1). Right-click opens the rack screen. Breaking it
 * drops the servers; their contents stay in the storage registry. Does not tick.
 */
public final class StorageRackBlock extends Block implements EntityBlock, NetworkBlock {

    public StorageRackBlock(Properties properties) {
        super(properties);
        registerDefaultState(stateDefinition.any().setValue(RackStatus.PROPERTY, RackStatus.OFFLINE));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(RackStatus.PROPERTY);
    }

    @Override
    public NodeKind nodeKind() {
        return NodeKind.RACK;
    }

    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new StorageRackBlockEntity(pos, state);
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
        if (player instanceof ServerPlayer serverPlayer && level.getBlockEntity(pos) instanceof StorageRackBlockEntity rack
                && !dev.rackmount.world.NetworkManager.get(serverPlayer.serverLevel()).denied(serverPlayer, pos, dev.rackmount.core.security.Permission.CONFIGURE)) {
            serverPlayer.openMenu(new SimpleMenuProvider((id, inventory, p) -> new StorageRackMenu(id, inventory, rack),
                    getName()), pos);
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
        if (!state.is(newState.getBlock()) && !level.isClientSide
                && level.getBlockEntity(pos) instanceof StorageRackBlockEntity rack) {
            for (ItemStack server : rack.removeAll()) {
                Block.popResource(level, pos, server);
            }
            if (level instanceof ServerLevel serverLevel) {
                NetworkManager.get(serverLevel).markStorageDirty(pos); // unmount now, not at the rebuild
            }
        }
        NetworkBlocks.removed(state, level, pos, newState);
        super.onRemove(state, level, pos, newState, movedByPiston);
    }
}
