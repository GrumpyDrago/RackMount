package dev.rackmount.content.block;

import dev.rackmount.content.blockentity.ComputeRackBlockEntity;
import dev.rackmount.content.blockentity.PatternRackBlockEntity;
import dev.rackmount.content.menu.ModuleRackMenu;
import dev.rackmount.core.network.NodeKind;
import dev.rackmount.core.security.Permission;
import dev.rackmount.world.NetworkManager;
import java.util.List;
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
 * The Pattern Rack and the Compute Rack (DESIGN.md §3.1, §9): racks with one-item slots. Right-click
 * opens the rack screen (Configure permission). Breaking it drops its patterns or modules. Does not
 * tick.
 */
public final class ModuleRackBlock extends Block implements EntityBlock, NetworkBlock {

    private final ModuleRackMenu.Kind kind;

    public ModuleRackBlock(ModuleRackMenu.Kind kind, Properties properties) {
        super(properties);
        this.kind = kind;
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
        return kind == ModuleRackMenu.Kind.PATTERN ? new PatternRackBlockEntity(pos, state) : new ComputeRackBlockEntity(pos, state);
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
        if (player instanceof ServerPlayer sp && !NetworkManager.get(sp.serverLevel()).denied(sp, pos, Permission.CONFIGURE)) {
            BlockEntity be = level.getBlockEntity(pos);
            if (be instanceof PatternRackBlockEntity rack) {
                sp.openMenu(new SimpleMenuProvider((id, inv, p) -> ModuleRackMenu.pattern(id, inv, rack), getName()), pos);
            } else if (be instanceof ComputeRackBlockEntity rack) {
                sp.openMenu(new SimpleMenuProvider((id, inv, p) -> ModuleRackMenu.compute(id, inv, rack), getName()), pos);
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
        if (!state.is(newState.getBlock()) && !level.isClientSide) {
            BlockEntity be = level.getBlockEntity(pos);
            List<ItemStack> drops = be instanceof PatternRackBlockEntity p ? p.removeAll()
                    : be instanceof ComputeRackBlockEntity c ? c.removeAll() : List.of();
            drops.forEach(s -> Block.popResource(level, pos, s));
            if (level instanceof ServerLevel serverLevel) {
                NetworkManager.get(serverLevel).markCraftingDirty(pos);
            }
        }
        NetworkBlocks.removed(state, level, pos, newState);
        super.onRemove(state, level, pos, newState, movedByPiston);
    }
}
