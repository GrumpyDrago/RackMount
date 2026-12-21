package dev.rackmount.gametest;

import dev.rackmount.content.RackmountBlocks;
import dev.rackmount.content.block.CableBlock;
import dev.rackmount.content.block.RackStatus;
import dev.rackmount.content.blockentity.CableBlockEntity;
import dev.rackmount.content.blockentity.InterfaceAdapter;
import dev.rackmount.core.network.NodeColor;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;

/** GameTest helpers for Interface Adapters on cables (DESIGN.md §3.1, §14.3). Positions are relative. */
public final class Adapters {

    private Adapters() {
    }

    /** An uncolored cable at {@code pos} (kept if one is there) with an adapter on each of {@code faces}. */
    public static void place(GameTestHelper h, BlockPos pos, Direction... faces) {
        BlockPos abs = h.absolutePos(pos);
        if (!(h.getLevel().getBlockState(abs).getBlock() instanceof CableBlock)) {
            CableBlock cable = RackmountBlocks.cable(NodeColor.NONE);
            h.getLevel().setBlockAndUpdate(abs, cable.stateAt(h.getLevel(), abs));
        }
        for (Direction face : faces) {
            CableBlock.addAdapter(h.getLevel(), abs, face);
        }
    }

    /** The adapter on {@code face} of the cable at {@code pos}, or null. */
    public static InterfaceAdapter find(GameTestHelper h, BlockPos pos, Direction face) {
        return h.getLevel().getBlockEntity(h.absolutePos(pos)) instanceof CableBlockEntity cable ? cable.adapter(face) : null;
    }

    public static InterfaceAdapter get(GameTestHelper h, BlockPos pos, Direction face) {
        InterfaceAdapter a = find(h, pos, face);
        if (a == null) {
            throw new GameTestAssertException("no Interface Adapter on " + face + " of " + pos);
        }
        return a;
    }

    public static RackStatus status(GameTestHelper h, BlockPos pos) {
        return h.getLevel().getBlockEntity(h.absolutePos(pos)) instanceof CableBlockEntity cable ? cable.status() : RackStatus.OFFLINE;
    }

    public static void assertOnline(GameTestHelper h, BlockPos pos) {
        RackStatus s = status(h, pos);
        h.assertTrue(s == RackStatus.ONLINE, "adapters at " + pos + " are " + s);
    }
}
