package dev.rackmount.content.block;

import dev.rackmount.content.RackMessages;
import dev.rackmount.content.blockentity.LoadBankRackBlockEntity;
import dev.rackmount.content.blockentity.RackBlockEntity;
import dev.rackmount.core.network.NodeKind;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.phys.BlockHitResult;

/**
 * Creative-only test load: draws a fixed amount of power and uses ports, with the normal rack
 * settings. Lets players and pack makers try power setups (DESIGN.md §3.1). Does not tick.
 */
public final class LoadBankRackBlock extends Block implements EntityBlock, NetworkBlock {

    public LoadBankRackBlock(Properties properties) {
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
        return new LoadBankRackBlockEntity(pos, state);
    }

    @Override
    protected void onPlace(BlockState state, Level level, BlockPos pos, BlockState oldState, boolean movedByPiston) {
        super.onPlace(state, level, pos, oldState, movedByPiston);
        NetworkBlocks.placed(state, level, pos, oldState);
    }

    @Override
    protected void onRemove(BlockState state, Level level, BlockPos pos, BlockState newState, boolean movedByPiston) {
        NetworkBlocks.removed(state, level, pos, newState);
        super.onRemove(state, level, pos, newState, movedByPiston);
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
        if (!level.isClientSide && level.getBlockEntity(pos) instanceof RackBlockEntity rack) {
            RackMessages.rackInfo(player, state, rack);
        }
        return InteractionResult.sidedSuccess(level.isClientSide);
    }
}