package dev.rackmount.content.item;

import dev.rackmount.content.RackmountBlocks;
import dev.rackmount.content.block.CableBlock;
import dev.rackmount.core.network.NodeColor;
import dev.rackmount.core.security.Permission;
import dev.rackmount.world.NetworkManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Places an Interface Adapter (DESIGN.md §3.1, §14.3). On a cable it goes on the clicked side. On any
 * other block it goes flat against the clicked face: into the cable in front of that face, or into a
 * new uncolored cable placed there if the space is free.
 */
public final class InterfaceAdapterItem extends Item {

    public InterfaceAdapterItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResult useOn(UseOnContext context) {
        Level level = context.getLevel();
        BlockPos clicked = context.getClickedPos();
        Direction face = context.getClickedFace();
        BlockPos pos;
        Direction side;
        if (level.getBlockState(clicked).getBlock() instanceof CableBlock) {
            pos = clicked;
            side = face;
        } else {
            pos = clicked.relative(face);
            side = face.getOpposite(); // flat against the clicked block
        }
        BlockState there = level.getBlockState(pos);
        boolean cable = there.getBlock() instanceof CableBlock;
        if (!cable && !there.canBeReplaced()) {
            return InteractionResult.FAIL;
        }
        if (cable && there.getValue(CableBlock.side(side)) == dev.rackmount.content.block.CableSide.ADAPTER) {
            return InteractionResult.FAIL;
        }
        if (!(level instanceof ServerLevel serverLevel)) {
            return InteractionResult.SUCCESS;
        }
        ServerPlayer player = context.getPlayer() instanceof ServerPlayer sp ? sp : null;
        if (player != null && cable && NetworkManager.get(serverLevel).denied(player, pos, Permission.BUILD)) {
            return InteractionResult.FAIL;
        }
        if (!cable) {
            CableBlock plain = RackmountBlocks.cable(NodeColor.NONE);
            if (!level.isUnobstructed(plain.defaultBlockState(), pos, net.minecraft.world.phys.shapes.CollisionContext.empty())) {
                return InteractionResult.FAIL;
            }
            level.setBlock(pos, plain.stateAt(level, pos), Block.UPDATE_ALL);
            if (player != null) {
                NetworkManager.get(serverLevel).placedBy(pos.immutable(), player); // as a placed cable (§10)
            }
        }
        if (!CableBlock.addAdapter(serverLevel, pos, side)) {
            return InteractionResult.FAIL;
        }
        BlockState placed = level.getBlockState(pos);
        level.playSound(null, pos, placed.getSoundType(level, pos, player).getPlaceSound(), SoundSource.BLOCKS, 1.0f, 1.0f);
        if (player == null || !player.getAbilities().instabuild) {
            context.getItemInHand().shrink(1);
        }
        return InteractionResult.CONSUME;
    }
}
