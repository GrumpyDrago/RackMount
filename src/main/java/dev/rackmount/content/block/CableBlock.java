package dev.rackmount.content.block;

import dev.rackmount.content.RackmountBlocks;
import dev.rackmount.content.RackmountItems;
import dev.rackmount.content.blockentity.CableBlockEntity;
import dev.rackmount.content.blockentity.InterfaceAdapter;
import dev.rackmount.content.menu.InterfaceAdapterMenu;
import dev.rackmount.core.network.NodeColor;
import dev.rackmount.core.network.NodeKind;
import dev.rackmount.core.security.Permission;
import dev.rackmount.world.NetworkManager;
import java.util.EnumMap;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.ItemInteractionResult;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.DyeItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Network cable (DESIGN.md §3.1, §4). One block per color. Never ticks. Each side shows nothing, an
 * arm to a connected network block, or an Interface Adapter flat against the block on that side
 * ({@link CableSide}); arms are visual only, real connectivity comes from the flood fill.
 *
 * <p>Interface Adapters are parts of the cable: up to one per side. A cable with any adapter is a
 * rack for the network ({@link NodeKind#RACK}) and has a {@link CableBlockEntity}; without adapters
 * it is plain cable and has none. Hitting an adapter breaks only that adapter; right-clicking it opens
 * its screen. Right-click with a dye to recolor, adapters included; that replaces the block, which
 * triggers a rebuild.
 */
public final class CableBlock extends Block implements NetworkBlock, EntityBlock {

    private static final Map<Direction, EnumProperty<CableSide>> SIDES = new EnumMap<>(Direction.class);
    /** Shapes by side layout: index = sum of side value × 3^direction. */
    private static final VoxelShape[] SHAPES = new VoxelShape[729];
    private static final VoxelShape CORE = Block.box(6, 6, 6, 10, 10, 10);
    private static final VoxelShape[] ARMS = new VoxelShape[6];
    private static final VoxelShape[] PLATES = new VoxelShape[6];

    static {
        for (Direction d : Direction.values()) {
            SIDES.put(d, EnumProperty.create(d.getSerializedName(), CableSide.class));
        }
        ARMS[Direction.DOWN.ordinal()] = Block.box(6, 0, 6, 10, 6, 10);
        ARMS[Direction.UP.ordinal()] = Block.box(6, 10, 6, 10, 16, 10);
        ARMS[Direction.NORTH.ordinal()] = Block.box(6, 6, 0, 10, 10, 6);
        ARMS[Direction.SOUTH.ordinal()] = Block.box(6, 6, 10, 10, 10, 16);
        ARMS[Direction.WEST.ordinal()] = Block.box(0, 6, 6, 6, 10, 10);
        ARMS[Direction.EAST.ordinal()] = Block.box(10, 6, 6, 16, 10, 10);
        // An adapter: a 12x12 plate 3 px thick on the side, on a stem to the core.
        PLATES[Direction.DOWN.ordinal()] = Shapes.or(Block.box(2, 0, 2, 14, 3, 14), Block.box(5, 3, 5, 11, 6, 11));
        PLATES[Direction.UP.ordinal()] = Shapes.or(Block.box(2, 13, 2, 14, 16, 14), Block.box(5, 10, 5, 11, 13, 11));
        PLATES[Direction.NORTH.ordinal()] = Shapes.or(Block.box(2, 2, 0, 14, 14, 3), Block.box(5, 5, 3, 11, 11, 6));
        PLATES[Direction.SOUTH.ordinal()] = Shapes.or(Block.box(2, 2, 13, 14, 14, 16), Block.box(5, 5, 10, 11, 11, 13));
        PLATES[Direction.WEST.ordinal()] = Shapes.or(Block.box(0, 2, 2, 3, 14, 14), Block.box(3, 5, 5, 6, 11, 11));
        PLATES[Direction.EAST.ordinal()] = Shapes.or(Block.box(13, 2, 2, 16, 14, 14), Block.box(10, 5, 5, 13, 11, 11));
    }

    private final NodeColor color;

    public CableBlock(NodeColor color, Properties properties) {
        super(properties);
        this.color = color;
        BlockState state = stateDefinition.any();
        for (EnumProperty<CableSide> side : SIDES.values()) {
            state = state.setValue(side, CableSide.NONE);
        }
        registerDefaultState(state);
    }

    /** The state property of one side. */
    public static EnumProperty<CableSide> side(Direction d) {
        return SIDES.get(d);
    }

    public NodeColor color() {
        return color;
    }

    @Override
    public NodeKind nodeKind() {
        return NodeKind.CABLE;
    }

    /** A cable carrying adapters is a rack (it uses ports and power). */
    @Override
    public NodeKind nodeKind(BlockState state) {
        return hasAdapter(state) ? NodeKind.RACK : NodeKind.CABLE;
    }

    @Override
    public NodeColor nodeColor(BlockState state) {
        return color;
    }

    public static boolean hasAdapter(BlockState state) {
        if (!(state.getBlock() instanceof CableBlock)) {
            return false;
        }
        for (EnumProperty<CableSide> side : SIDES.values()) {
            if (state.getValue(side) == CableSide.ADAPTER) {
                return true;
            }
        }
        return false;
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        SIDES.values().forEach(builder::add);
    }

    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return hasAdapter(state) ? new CableBlockEntity(pos, state) : null; // plain cable: no block entity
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
            state = state.setValue(SIDES.get(d), connectsTo(neighbor) ? CableSide.CABLE : CableSide.NONE);
        }
        return state;
    }

    /** The plain-cable state at {@code pos} (as if placed there now). */
    public BlockState stateAt(LevelReader level, BlockPos pos) {
        BlockState state = defaultBlockState();
        for (Direction d : Direction.values()) {
            state = state.setValue(SIDES.get(d), connectsTo(level.getBlockState(pos.relative(d))) ? CableSide.CABLE : CableSide.NONE);
        }
        return state;
    }

    @Override
    protected BlockState updateShape(BlockState state, Direction direction, BlockState neighborState,
                                     LevelAccessor level, BlockPos pos, BlockPos neighborPos) {
        if (state.getValue(SIDES.get(direction)) == CableSide.ADAPTER) {
            return state; // the adapter stays whatever is in front of it
        }
        return state.setValue(SIDES.get(direction), connectsTo(neighborState) ? CableSide.CABLE : CableSide.NONE);
    }

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        int index = 0;
        for (int i = 5; i >= 0; i--) {
            index = index * 3 + state.getValue(SIDES.get(Direction.values()[i])).ordinal();
        }
        VoxelShape shape = SHAPES[index];
        if (shape == null) {
            shape = CORE;
            for (Direction d : Direction.values()) {
                CableSide s = state.getValue(SIDES.get(d));
                if (s == CableSide.CABLE) {
                    shape = Shapes.or(shape, ARMS[d.ordinal()]);
                } else if (s == CableSide.ADAPTER) {
                    shape = Shapes.or(shape, PLATES[d.ordinal()]);
                }
            }
            shape = shape.optimize();
            SHAPES[index] = shape; // a benign race: every thread computes the same shape
        }
        return shape;
    }

    /** The side whose adapter contains {@code hit} (a world position on this block), or null. */
    public static Direction adapterAt(BlockState state, BlockPos pos, Vec3 hit) {
        if (!(state.getBlock() instanceof CableBlock)) {
            return null;
        }
        Vec3 local = hit.subtract(pos.getX(), pos.getY(), pos.getZ());
        for (Direction d : Direction.values()) {
            if (state.getValue(SIDES.get(d)) != CableSide.ADAPTER) {
                continue;
            }
            for (AABB box : PLATES[d.ordinal()].toAabbs()) {
                if (box.inflate(0.002).contains(local)) {
                    return d;
                }
            }
        }
        return null;
    }

    private static Direction adapterLookedAt(BlockState state, BlockPos pos, Player player) {
        HitResult hit = player.pick(player.blockInteractionRange(), 1.0f, false);
        return hit instanceof BlockHitResult b && b.getBlockPos().equals(pos) ? adapterAt(state, pos, hit.getLocation()) : null;
    }

    // ---- adapters as parts ---------------------------------------------------------------------

    /**
     * Main thread: puts an Interface Adapter on side {@code face} of the cable at {@code pos}. Returns
     * false if there is no cable or that side already has one.
     */
    public static boolean addAdapter(ServerLevel level, BlockPos pos, Direction face) {
        BlockState state = level.getBlockState(pos);
        if (!(state.getBlock() instanceof CableBlock) || state.getValue(SIDES.get(face)) == CableSide.ADAPTER) {
            return false;
        }
        level.setBlock(pos, state.setValue(SIDES.get(face), CableSide.ADAPTER), Block.UPDATE_ALL); // creates the block entity
        if (level.getBlockEntity(pos) instanceof CableBlockEntity be) {
            be.adapter(face);
            be.setChanged();
        }
        level.invalidateCapabilities(pos);
        NetworkManager.get(level).markDirty(pos); // the cable becomes (or stays) a rack: rebuild
        return true;
    }

    /**
     * Main thread: takes the adapter on {@code face} off the cable. Its buffered items drop, its fluid
     * and chemical go back to the network (§14.3); the adapter item drops unless {@code keepItem}.
     */
    public static void removeAdapter(ServerLevel level, BlockPos pos, Direction face, boolean keepItem) {
        BlockState state = level.getBlockState(pos);
        if (!(state.getBlock() instanceof CableBlock cable) || !(level.getBlockEntity(pos) instanceof CableBlockEntity be)) {
            return;
        }
        InterfaceAdapter a = be.adapter(face);
        if (a == null) {
            return;
        }
        dropContents(level, pos, a, !keepItem);
        be.forget(face);
        BlockState neighbor = level.getBlockState(pos.relative(face));
        BlockState next = state.setValue(SIDES.get(face), cable.connectsTo(neighbor) ? CableSide.CABLE : CableSide.NONE);
        level.setBlock(pos, next, Block.UPDATE_ALL);
        if (!hasAdapter(next)) {
            level.removeBlockEntity(pos); // plain cable again
        }
        level.invalidateCapabilities(pos);
        NetworkManager.get(level).markDirty(pos);
    }

    private static void dropContents(ServerLevel level, BlockPos pos, InterfaceAdapter a, boolean adapterItem) {
        for (ItemStack stack : a.removeAllItems()) {
            Block.popResource(level, pos, stack);
        }
        if (adapterItem) {
            Block.popResource(level, pos, new ItemStack(RackmountItems.INTERFACE_ADAPTER.get()));
        }
        NetworkManager.get(level).interfaceRemoved(pos, a.facing(), a.takeFluids(), a.takeChemicals());
    }

    @Override
    public boolean onDestroyedByPlayer(BlockState state, Level level, BlockPos pos, Player player, boolean willHarvest,
                                       FluidState fluid) {
        Direction face = player == null ? null : adapterLookedAt(state, pos, player);
        if (face == null) {
            return super.onDestroyedByPlayer(state, level, pos, player, willHarvest, fluid); // the whole cable
        }
        if (level instanceof ServerLevel serverLevel) {
            removeAdapter(serverLevel, pos, face, player.getAbilities().instabuild);
        }
        return false; // the cable stays
    }

    @Override
    public ItemStack getCloneItemStack(BlockState state, HitResult target, LevelReader level, BlockPos pos, Player player) {
        if (adapterAt(state, pos, target.getLocation()) != null) {
            return new ItemStack(RackmountItems.INTERFACE_ADAPTER.get());
        }
        return super.getCloneItemStack(state, target, level, pos, player);
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
        Direction face = adapterAt(state, pos, hit.getLocation());
        if (face == null) {
            return InteractionResult.PASS;
        }
        if (player instanceof ServerPlayer sp && level.getBlockEntity(pos) instanceof CableBlockEntity be
                && be.adapter(face) != null && !NetworkManager.get(sp.serverLevel()).denied(sp, pos, Permission.CONFIGURE)) {
            InterfaceAdapter a = be.adapter(face);
            sp.openMenu(new SimpleMenuProvider((id, inventory, p) -> new InterfaceAdapterMenu(id, inventory, a),
                    RackmountItems.INTERFACE_ADAPTER.get().getDescription()), buf -> {
                buf.writeBlockPos(pos);
                buf.writeEnum(face);
            });
        }
        return InteractionResult.sidedSuccess(level.isClientSide);
    }

    // ---- rebuild triggers ----------------------------------------------------------------------

    @Override
    protected void onPlace(BlockState state, Level level, BlockPos pos, BlockState oldState, boolean movedByPiston) {
        super.onPlace(state, level, pos, oldState, movedByPiston);
        NetworkBlocks.placed(state, level, pos, oldState);
    }

    @Override
    protected void onRemove(BlockState state, Level level, BlockPos pos, BlockState newState, boolean movedByPiston) {
        if (!state.is(newState.getBlock()) && !(newState.getBlock() instanceof CableBlock)
                && level instanceof ServerLevel serverLevel && level.getBlockEntity(pos) instanceof CableBlockEntity be) {
            for (InterfaceAdapter a : be.adapters()) {
                dropContents(serverLevel, pos, a, true); // the whole cable is gone (a recolor keeps them)
            }
        }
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
        if (player instanceof ServerPlayer sp && NetworkManager.get(sp.serverLevel()).denied(sp, pos, Permission.BUILD)) {
            return ItemInteractionResult.CONSUME;
        }
        if (!level.isClientSide) {
            // The adapters move to the recolored cable with everything they hold.
            CompoundTag saved = level.getBlockEntity(pos) instanceof CableBlockEntity be
                    ? be.saveWithoutMetadata(level.registryAccess()) : null;
            level.setBlock(pos, target.withPropertiesOf(state), Block.UPDATE_ALL);
            if (saved != null && level.getBlockEntity(pos) instanceof CableBlockEntity moved) {
                moved.loadWithComponents(saved, level.registryAccess());
                moved.setChanged();
            }
            if (!player.getAbilities().instabuild) {
                stack.shrink(1);
            }
        }
        return ItemInteractionResult.sidedSuccess(level.isClientSide);
    }
}
