package dev.rackmount.content.block;

import dev.rackmount.content.RackmountBlocks;
import dev.rackmount.core.network.NodeColor;
import dev.rackmount.core.network.NodeKind;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.ItemInteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.DyeItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.PipeBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Network cable (DESIGN.md §3.1, §4). One block per color. Never ticks. The six connection
 * properties are visual only; real connectivity comes from the flood fill. Right-click with a dye
 * to recolor; that replaces the block, which triggers a rebuild.
 */
public final class CableBlock extends Block implements NetworkBlock {

    private static final Map<Direction, BooleanProperty> SIDES = PipeBlock.PROPERTY_BY_DIRECTION;
    private static final VoxelShape[] SHAPES = buildShapes();

    private final NodeColor color;

    public CableBlock(NodeColor color, Properties properties) {
        super(properties);
        this.color = color;
        BlockState state = stateDefinition.any();
        for (BooleanProperty side : SIDES.values()) {
            state = state.setValue(side, false);
        }
        registerDefaultState(state);
    }

    public NodeColor color() {
        return color;
    }

    @Override
    public NodeKind nodeKind() {
        return NodeKind.CABLE;
    }

    @Override
    public NodeColor nodeColor(BlockState state) {
        return color;
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        SIDES.values().forEach(builder::add);
    }

    // ---- visual connections --------------------------------------------------------------------

    private boolean connectsTo(BlockState neighbor) {
        return neighbor.getBlock() instanceof NetworkBlock block && block.nodeColor(neighbor).connectsTo(color);
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        BlockState state = defaultBlockState();
        for (Direction d : Direction.values()) {
            BlockState neighbor = context.getLevel().getBlockState(context.getClickedPos().relative(d));
            state = state.setValue(SIDES.get(d), connectsTo(neighbor));
        }
        return state;
    }

    @Override
    protected BlockState updateShape(BlockState state, Direction direction, BlockState neighborState,
                                     LevelAccessor level, BlockPos pos, BlockPos neighborPos) {
        return state.setValue(SIDES.get(direction), connectsTo(neighborState));
    }

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        int mask = 0;
        for (Direction d : Direction.values()) {
            if (state.getValue(SIDES.get(d))) {
                mask |= 1 << d.ordinal();
            }
        }
        return SHAPES[mask];
    }

    private static VoxelShape[] buildShapes() {
        VoxelShape core = Block.box(6, 6, 6, 10, 10, 10);
        VoxelShape[] arms = new VoxelShape[6];
        arms[Direction.DOWN.ordinal()] = Block.box(6, 0, 6, 10, 6, 10);
        arms[Direction.UP.ordinal()] = Block.box(6, 10, 6, 10, 16, 10);
        arms[Direction.NORTH.ordinal()] = Block.box(6, 6, 0, 10, 10, 6);
        arms[Direction.SOUTH.ordinal()] = Block.box(6, 6, 10, 10, 10, 16);
        arms[Direction.WEST.ordinal()] = Block.box(0, 6, 6, 6, 10, 10);
        arms[Direction.EAST.ordinal()] = Block.box(10, 6, 6, 16, 10, 10);
        VoxelShape[] shapes = new VoxelShape[64];
        for (int mask = 0; mask < 64; mask++) {
            VoxelShape shape = core;
            for (int i = 0; i < 6; i++) {
                if ((mask & (1 << i)) != 0) {
                    shape = Shapes.or(shape, arms[i]);
                }
            }
            shapes[mask] = shape.optimize();
        }
        return shapes;
    }

    // ---- rebuild triggers ----------------------------------------------------------------------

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

    // ---- recolor -------------------------------------------------------------------------------

    @Override
    protected ItemInteractionResult useItemOn(ItemStack stack, BlockState state, Level level, BlockPos pos,
                                              Player player, InteractionHand hand, BlockHitResult hit) {
        if (!(stack.getItem() instanceof DyeItem dye)) {
            return ItemInteractionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION;
        }
        CableBlock target = RackmountBlocks.cable(RackmountBlocks.nodeColor(dye.getDyeColor()));
        if (target == this) {
            return ItemInteractionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION;
        }
        if (player instanceof net.minecraft.server.level.ServerPlayer sp
                && dev.rackmount.world.NetworkManager.get(sp.serverLevel()).denied(sp, pos, dev.rackmount.core.security.Permission.BUILD)) {
            return ItemInteractionResult.CONSUME;
        }
        if (!level.isClientSide) {
            level.setBlock(pos, target.withPropertiesOf(state), Block.UPDATE_ALL);
            if (!player.getAbilities().instabuild) {
                stack.shrink(1);
            }
        }
        return ItemInteractionResult.sidedSuccess(level.isClientSide);
    }
}
