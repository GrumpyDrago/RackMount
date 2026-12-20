package dev.rackmount.content.block;

import dev.rackmount.core.network.NetworkIndex;
import dev.rackmount.core.network.NodeKind;
import dev.rackmount.core.network.PortBudget;
import dev.rackmount.core.network.Topology;
import dev.rackmount.world.NetworkManager;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.phys.BlockHitResult;

/** Defines a network (DESIGN.md §3.1). Does not tick (CLAUDE.md rule 4). */
public final class ControllerBlock extends Block implements NetworkBlock {

    public static final EnumProperty<ControllerStatus> STATUS = EnumProperty.create("status", ControllerStatus.class);

    public ControllerBlock(Properties properties) {
        super(properties);
        registerDefaultState(stateDefinition.any().setValue(STATUS, ControllerStatus.OFFLINE));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(STATUS);
    }

    @Override
    public NodeKind nodeKind() {
        return NodeKind.CONTROLLER;
    }

    @Override
    protected void onPlace(BlockState state, Level level, BlockPos pos, BlockState oldState, boolean movedByPiston) {
        super.onPlace(state, level, pos, oldState, movedByPiston);
        NetworkBlocks.placed(state, level, pos, oldState);
    }

    @Override
    protected void onRemove(BlockState state, Level level, BlockPos pos, BlockState newState, boolean movedByPiston) {
        NetworkBlocks.removed(state, level, pos, newState);
        if (!state.is(newState.getBlock()) && level instanceof ServerLevel serverLevel) {
            NetworkManager.get(serverLevel).controllerRemoved(pos); // its stored energy is lost
        }
        super.onRemove(state, level, pos, newState, movedByPiston);
    }

    /**
     * Right-click: opens the Controller screen (network summary, machine groups, DESIGN.md §7.5) when
     * the network has exactly this Controller; otherwise reports the network in chat.
     */
    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
        if (!(level instanceof ServerLevel serverLevel)) {
            return InteractionResult.SUCCESS;
        }
        NetworkManager manager = NetworkManager.get(serverLevel);
        var key = manager.keyAt(pos);
        if (key.isPresent() && key.get().controller().equals(pos) && player instanceof net.minecraft.server.level.ServerPlayer sp) {
            if (manager.denied(sp, pos, dev.rackmount.core.security.Permission.VIEW)) {
                return InteractionResult.CONSUME;
            }
            sp.openMenu(new net.minecraft.world.SimpleMenuProvider((id, inventory, p) ->
                    new dev.rackmount.content.menu.ControllerMenu(id, inventory, serverLevel, pos, key.get()), getName()), pos);
            return InteractionResult.CONSUME;
        }
        var network = manager.networkAt(pos);
        if (network.isEmpty()) {
            player.displayClientMessage(Component.translatable("message.rackmount.controller.building"), false);
            return InteractionResult.CONSUME;
        }
        NetworkIndex.Network<BlockPos> n = network.get();
        Topology<BlockPos> t = n.topology();
        PortBudget.Allocation<BlockPos> ports = manager.ports(n);
        player.displayClientMessage(Component.translatable("message.rackmount.controller.status",
                Component.translatable("status.rackmount." + ControllerStatus.of(t.status()).getSerializedName()),
                t.size(), t.count(NodeKind.CABLE), t.count(NodeKind.SWITCH_RACK)), false);
        player.displayClientMessage(Component.translatable("message.rackmount.controller.ports",
                ports.used(), ports.capacity()), false);
        dev.rackmount.content.RackMessages.power(player, manager, pos);
        if (ports.switchesIgnored() > 0) {
            player.displayClientMessage(Component.translatable("message.rackmount.controller.switches_ignored",
                    ports.switchesIgnored()), false);
        }
        return InteractionResult.CONSUME;
    }
}
