package dev.rackmount.content.block;

import dev.rackmount.config.RackmountConfig;
import dev.rackmount.content.blockentity.SecurityRackBlockEntity;
import dev.rackmount.content.menu.SecurityRackMenu;
import dev.rackmount.core.network.NodeKind;
import dev.rackmount.security.CardHolder;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.phys.BlockHitResult;
import net.neoforged.neoforge.common.util.FakePlayer;

/**
 * Access control for its network (DESIGN.md §10). The player who places it owns it; only the owner
 * (or an operator when {@code opsBypassSecurity} is on) opens its screen. Breaking it drops its
 * cards and opens the network. Does not tick.
 */
public final class SecurityRackBlock extends Block implements EntityBlock, NetworkBlock {

    public SecurityRackBlock(Properties properties) {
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
        return new SecurityRackBlockEntity(pos, state);
    }

    @Override
    public void setPlacedBy(Level level, BlockPos pos, BlockState state, LivingEntity placer, ItemStack stack) {
        super.setPlacedBy(level, pos, state, placer, stack);
        if (!level.isClientSide && placer instanceof Player player && !(player instanceof FakePlayer)
                && level.getBlockEntity(pos) instanceof SecurityRackBlockEntity rack) {
            rack.setOwner(new CardHolder(player.getUUID(), player.getGameProfile().getName()));
        }
    }

    /** The owner, or an operator if operators bypass security. */
    public static boolean mayEdit(ServerPlayer player, SecurityRackBlockEntity rack) {
        return rack.owner().map(o -> o.id().equals(player.getUUID())).orElse(false)
                || (RackmountConfig.OPS_BYPASS_SECURITY.get() && player.hasPermissions(2));
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
        if (player instanceof ServerPlayer serverPlayer && level.getBlockEntity(pos) instanceof SecurityRackBlockEntity rack) {
            if (mayEdit(serverPlayer, rack)) {
                serverPlayer.openMenu(new SimpleMenuProvider((id, inventory, p) -> new SecurityRackMenu(id, inventory, rack),
                        getName()), buf -> {
                    buf.writeBlockPos(pos);
                    buf.writeUtf(rack.owner().map(CardHolder::name).orElse(""));
                });
            } else {
                player.displayClientMessage(Component.translatable("message.rackmount.security.owner_only",
                        rack.owner().map(CardHolder::name).orElse("?")), true);
            }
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
                && level.getBlockEntity(pos) instanceof SecurityRackBlockEntity rack) {
            for (ItemStack card : rack.removeAll()) {
                Block.popResource(level, pos, card);
            }
            if (level instanceof net.minecraft.server.level.ServerLevel serverLevel) {
                dev.rackmount.world.NetworkManager.get(serverLevel).securityRackRemoved(pos);
            }
        }
        NetworkBlocks.removed(state, level, pos, newState);
        super.onRemove(state, level, pos, newState, movedByPiston);
    }
}
