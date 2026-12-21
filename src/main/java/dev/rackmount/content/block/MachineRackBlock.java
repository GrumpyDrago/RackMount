package dev.rackmount.content.block;

import dev.rackmount.content.blockentity.MachineRackBlockEntity;
import dev.rackmount.content.menu.MachineRackMenu;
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
 * Runs one Machine Server (DESIGN.md §3.1, §7). Right-click opens the rack screen. Breaking it drops
 * the server and everything in its slots, and takes it out of its group. Does not tick.
 */
public final class MachineRackBlock extends Block implements EntityBlock, NetworkBlock {

    public MachineRackBlock(Properties properties) {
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
        return new MachineRackBlockEntity(pos, state);
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
        if (player instanceof ServerPlayer serverPlayer && level.getBlockEntity(pos) instanceof MachineRackBlockEntity rack
                && !dev.rackmount.world.NetworkManager.get(serverPlayer.serverLevel()).denied(serverPlayer, pos, dev.rackmount.core.security.Permission.CONFIGURE)) {
            open(serverPlayer, rack);
        }
        return InteractionResult.sidedSuccess(level.isClientSide);
    }

    /** Opens the rack's screen; the packet carries its layout (DESIGN.md §7.6). */
    public static void open(ServerPlayer player, MachineRackBlockEntity rack) {
        rack.settleLayout();
        player.openMenu(new SimpleMenuProvider((id, inventory, p) -> new MachineRackMenu(id, inventory, rack),
                rack.getBlockState().getBlock().getName()), buf -> MachineRackMenu.writeOpen(buf, rack));
    }

    @Override
    protected void onPlace(BlockState state, Level level, BlockPos pos, BlockState oldState, boolean movedByPiston) {
        super.onPlace(state, level, pos, oldState, movedByPiston);
        NetworkBlocks.placed(state, level, pos, oldState);
    }

    @Override
    protected void onRemove(BlockState state, Level level, BlockPos pos, BlockState newState, boolean movedByPiston) {
        if (!state.is(newState.getBlock()) && level instanceof ServerLevel serverLevel
                && level.getBlockEntity(pos) instanceof MachineRackBlockEntity rack) {
            for (ItemStack stack : rack.removeAll()) {
                Block.popResource(level, pos, stack);
            }
            NetworkManager.get(serverLevel).machineRemoved(pos, rack.takeFluids(), rack.takeTank()); // leaves its group, stops at once
        }
        NetworkBlocks.removed(state, level, pos, newState);
        super.onRemove(state, level, pos, newState, movedByPiston);
    }
}
