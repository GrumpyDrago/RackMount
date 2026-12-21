package dev.rackmount.compat.mekanism;

import java.util.ArrayList;
import java.util.List;
import mekanism.api.RelativeSide;
import mekanism.common.lib.transmitter.TransmissionType;
import mekanism.common.tile.base.TileEntityMekanism;
import mekanism.common.tile.component.config.DataType;
import mekanism.common.tile.interfaces.ISideConfiguration;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;

/**
 * The Mekanism half of the comparison setups (DESIGN.md §16.3): 32 basic Enrichment Chambers in
 * two rows, powered by a Creative Energy Cube through Advanced Universal Cables, as a player would
 * build them. Benchmark only; needs Mekanism (CLAUDE.md rule 7).
 *
 * <p>Blocks placed with {@code setBlock} get no item components, so every Mekanism side would be
 * off: the item's components (its default side configuration) are applied as a placed item would.
 * Default for a basic machine: items in on every side but the right (output) and back (energy slot).
 */
public final class MekanismRig {

    /** The two rows of machines (z) and the machines' x positions: 2, 4, ... 32. */
    public static final int[] ROWS = {2, 6};
    public static final int PER_ROW = 16;
    public static final int MACHINE_Y = 2;
    /** Machines face south: their right side is then east or west (between two machines). */
    public static final Direction FACING = Direction.SOUTH;

    private MekanismRig() {
    }

    public static Block block(String id) {
        Block b = BuiltInRegistries.BLOCK.get(ResourceLocation.parse(id));
        if (b == Blocks.AIR) {
            throw new GameTestAssertException("no block " + id);
        }
        return b;
    }

    /** Sets a block's state property by name and value name, if it has one. */
    public static BlockState with(BlockState state, String name, String value) {
        for (Property<?> p : state.getProperties()) {
            if (p.getName().equals(name)) {
                return set(state, p, value);
            }
        }
        return state;
    }

    private static <T extends Comparable<T>> BlockState set(BlockState state, Property<T> p, String value) {
        return p.getValue(value).map(v -> state.setValue(p, v))
                .orElseThrow(() -> new GameTestAssertException(p.getName() + " has no value " + value));
    }

    /** Places a Mekanism block facing {@code facing} with its item's default components. */
    private static TileEntityMekanism place(GameTestHelper h, BlockPos pos, String id, Direction facing) {
        Block b = block(id);
        h.setBlock(pos, with(b.defaultBlockState(), "facing", facing.getSerializedName()));
        BlockEntity be = h.getBlockEntity(pos);
        if (!(be instanceof TileEntityMekanism tile)) {
            throw new GameTestAssertException(id + " has no Mekanism block entity at " + pos);
        }
        tile.applyComponentsFromItemStack(new ItemStack(b.asItem()));
        tile.setChanged();
        return tile;
    }

    /** A Creative Energy Cube whose front (its output) faces {@code facing}. */
    public static void creativeCube(GameTestHelper h, BlockPos pos, Direction facing) {
        TileEntityMekanism tile = place(h, pos, "mekanism:creative_energy_cube", facing);
        // Its item has no side configuration: set the front to energy output, ejecting, as a player
        // would with a Configurator.
        if (!(tile instanceof ISideConfiguration config)) {
            throw new GameTestAssertException("creative energy cube has no side configuration");
        }
        var energy = config.getConfig().getConfig(TransmissionType.ENERGY);
        for (RelativeSide side : RelativeSide.values()) {
            energy.setDataType(side == RelativeSide.FRONT ? DataType.OUTPUT : DataType.INPUT, side);
        }
        energy.setEjecting(true);
        // A placed cube starts empty (the creative tab's is full); a creative cube stays full once filled.
        tile.setEnergy(0, tile.getMaxEnergy(0, null), null);
        if (tile.getDirection() != facing) {
            throw new GameTestAssertException("creative energy cube faces " + tile.getDirection() + ", not " + facing);
        }
        h.getLevel().invalidateCapabilities(h.absolutePos(pos));
        h.getLevel().updateNeighborsAt(h.absolutePos(pos), tile.getBlockState().getBlock());
    }

    /** The machine positions (relative). */
    public static List<BlockPos> machines() {
        List<BlockPos> out = new ArrayList<>();
        for (int z : ROWS) {
            for (int i = 0; i < PER_ROW; i++) {
                out.add(new BlockPos(2 + 2 * i, MACHINE_Y, z));
            }
        }
        return out;
    }

    /** The side of a machine its outputs come out of (world direction). */
    public static Direction outputSide() {
        return RelativeSide.RIGHT.getDirection(FACING);
    }

    /**
     * Places the 32 Enrichment Chambers, the cables under them and the Creative Energy Cube.
     * Checks that the side configuration took (top: input, right: output).
     */
    public static void build(GameTestHelper h) {
        Direction right = outputSide();
        if (right.getAxis() != Direction.Axis.X) {
            throw new GameTestAssertException("machine output side " + right + " is not between two machines");
        }
        for (BlockPos m : machines()) {
            TileEntityMekanism tile = place(h, m, "mekanism:enrichment_chamber", FACING);
            if (tile instanceof ISideConfiguration config) {
                var items = config.getConfig().getConfig(TransmissionType.ITEM);
                if (items == null || items.getDataType(RelativeSide.TOP) != DataType.INPUT
                        || items.getDataType(RelativeSide.RIGHT) != DataType.OUTPUT) {
                    throw new GameTestAssertException("enrichment chamber side configuration did not apply");
                }
            }
        }
        // Cables: under every machine row (x 1..32), joined along x = 1; the cube at (0, 1, 4).
        Block cable = block("mekanism:advanced_universal_cable");
        for (int z : ROWS) {
            for (int x = 1; x <= 2 * PER_ROW; x++) {
                h.setBlock(new BlockPos(x, MACHINE_Y - 1, z), cable);
            }
        }
        for (int z = ROWS[0]; z <= ROWS[1]; z++) {
            h.setBlock(new BlockPos(1, MACHINE_Y - 1, z), cable);
        }
        creativeCube(h, new BlockPos(0, MACHINE_Y - 1, 4), Direction.EAST);
    }

    /** Waits until every machine has energy (the cables have formed and carry it). */
    public static String waiting(GameTestHelper h) {
        int unpowered = 0;
        for (BlockPos m : machines()) {
            if (!(h.getBlockEntity(m) instanceof TileEntityMekanism tile) || tile.getEnergy(0, null) <= 0) {
                unpowered++;
            }
        }
        if (unpowered == 0) {
            return null;
        }
        BlockPos cube = new BlockPos(0, MACHINE_Y - 1, 4);
        String cubeInfo = h.getBlockEntity(cube) instanceof TileEntityMekanism t
                ? "cube energy " + t.getEnergy(0, null) + " facing " + t.getDirection()
                + " front " + ((ISideConfiguration) t).getConfig().getConfig(TransmissionType.ENERGY).getDataType(RelativeSide.FRONT)
                + " ejecting " + ((ISideConfiguration) t).getConfig().getConfig(TransmissionType.ENERGY).isEjecting()
                : "no cube";
        var cap = h.getLevel().getCapability(net.neoforged.neoforge.capabilities.Capabilities.EnergyStorage.BLOCK,
                h.absolutePos(cube.east()), Direction.WEST);
        BlockEntity cableBe = h.getBlockEntity(cube.east());
        return unpowered + " machines without power (" + cubeInfo + "; cable " + (cableBe == null ? null : cableBe.getClass().getSimpleName())
                + " FE cap " + (cap == null ? null : cap.getEnergyStored() + "/" + cap.getMaxEnergyStored()) + ")";
    }
}
