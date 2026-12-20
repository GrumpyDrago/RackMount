package dev.rackmount.content.block;

import dev.rackmount.content.blockentity.TerminalBlockEntity;
import dev.rackmount.content.menu.TerminalMenu;
import dev.rackmount.core.network.NodeKind;
import dev.rackmount.world.NetworkManager;
import dev.rackmount.world.TerminalSession;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.phys.BlockHitResult;

/** Player access to the network's storage (DESIGN.md §3.1). Right-click opens it. Does not tick. */
public final class TerminalBlock extends Block implements EntityBlock, NetworkBlock {

    /** A Pattern Terminal: the Terminal screen plus pattern encoding (DESIGN.md §9.1). */
    private final boolean patterns;

    public TerminalBlock(boolean patterns, Properties properties) {
        super(properties);
        this.patterns = patterns;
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
        return new TerminalBlockEntity(pos, state);
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
        if (player instanceof ServerPlayer serverPlayer && level instanceof ServerLevel serverLevel) {
            open(serverPlayer, serverLevel, pos);
        }
        return InteractionResult.sidedSuccess(level.isClientSide);
    }

    /** Opens the terminal at {@code pos} for {@code player}. Returns its session if it opened. */
    public static Optional<TerminalSession> open(ServerPlayer player, ServerLevel level, BlockPos pos) {
        NetworkManager manager = NetworkManager.get(level);
        if (manager.denied(player, pos, dev.rackmount.core.security.Permission.VIEW)) {
            return Optional.empty();
        }
        Optional<TerminalSession> session = manager.openTerminal(player, pos);
        if (session.isEmpty()) {
            player.displayClientMessage(Component.translatable("message.rackmount.terminal.not_connected"), true);
            return Optional.empty();
        }
        return openMenu(player, level, pos, session.get());
    }

    /** Opens the Terminal screen for a session (block or wireless). */
    public static Optional<TerminalSession> openMenu(ServerPlayer player, ServerLevel level, BlockPos pos, TerminalSession s) {
        Optional<TerminalSession> session = Optional.of(s);
        boolean patterns = level.getBlockState(pos).getBlock() instanceof TerminalBlock t && t.patterns && !s.isWireless();
        var opened = player.openMenu(new SimpleMenuProvider((id, inventory, p) -> {
            TerminalMenu menu = new TerminalMenu(id, inventory, level, pos, s, patterns);
            s.attach(menu);
            return menu;
        }, Component.translatable(patterns ? "block.rackmount.pattern_terminal" : "block.rackmount.terminal")), pos);
        if (opened.isEmpty()) {
            s.close();
            return Optional.empty();
        }
        return session;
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
}
