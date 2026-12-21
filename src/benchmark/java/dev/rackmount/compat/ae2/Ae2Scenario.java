package dev.rackmount.compat.ae2;

import appeng.api.config.Actionable;
import appeng.api.networking.IGrid;
import appeng.api.networking.pathing.ChannelMode;
import appeng.api.networking.security.IActionSource;
import appeng.api.parts.PartHelper;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.GenericStack;
import appeng.api.util.AEColor;
import appeng.blockentity.storage.DriveBlockEntity;
import appeng.core.AEConfig;
import appeng.core.definitions.AEBlocks;
import appeng.core.definitions.AEItems;
import appeng.core.definitions.AEParts;
import appeng.parts.automation.ExportBusPart;
import dev.rackmount.compat.mekanism.MekanismRig;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;

/**
 * Scenario A with Applied Energistics 2 (DESIGN.md §16.3): the Mekanism rig, an ME Export Bus on
 * top of every machine (iron ore in) and an ME Import Bus on its output side (dust out), all on
 * ME Glass Cable to an ME Controller, a Creative Energy Cell and an ME Drive with a 64k cell.
 * Channels are set to infinite so the 65 devices need no dense cabling (the ME pathing runs only
 * when the network changes, never while it is timed). Benchmark only (CLAUDE.md rule 7).
 */
public final class Ae2Scenario implements dev.rackmount.benchmark.Scenario {

    private static final int BUS_Y = MekanismRig.MACHINE_Y + 1;
    /** Row cables end at x = 34; the column there joins the rows and the controller. */
    private static final int JOIN_X = 34;
    private static final BlockPos CONTROLLER = new BlockPos(JOIN_X + 1, BUS_Y, 4);
    private static final BlockPos CELL = CONTROLLER.east();
    private static final BlockPos DRIVE = CONTROLLER.south();

    private final long ore;
    private boolean stored;
    private ChannelMode previous;

    public Ae2Scenario(long ore) {
        this.ore = ore;
    }

    @Override
    public String name() {
        return "Mekanism + AE2";
    }

    private static void cable(GameTestHelper h, BlockPos rel) {
        PartHelper.setPart(h.getLevel(), h.absolutePos(rel), null, null, AEParts.GLASS_CABLE.item(AEColor.TRANSPARENT));
    }

    @Override
    public void build(GameTestHelper h) {
        previous = AEConfig.instance().getChannelMode();
        AEConfig.instance().setChannelModel(ChannelMode.INFINITE);
        MekanismRig.build(h);
        Direction out = MekanismRig.outputSide();
        AEItemKey oreKey = AEItemKey.of(Items.IRON_ORE);
        for (int z : MekanismRig.ROWS) {
            for (int x = 1; x <= JOIN_X; x++) {
                cable(h, new BlockPos(x, BUS_Y, z));
            }
        }
        for (int z = MekanismRig.ROWS[0]; z <= MekanismRig.ROWS[1]; z++) {
            cable(h, new BlockPos(JOIN_X, BUS_Y, z));
        }
        for (BlockPos m : MekanismRig.machines()) {
            ExportBusPart export = PartHelper.setPart(h.getLevel(), h.absolutePos(m.above()), Direction.DOWN, null,
                    AEParts.EXPORT_BUS.get());
            if (export == null) {
                throw new GameTestAssertException("export bus not placed at " + m.above());
            }
            export.getConfig().setStack(0, new GenericStack(oreKey, 1));
            BlockPos side = m.relative(out);
            cable(h, side);
            if (PartHelper.setPart(h.getLevel(), h.absolutePos(side), out.getOpposite(), null, AEParts.IMPORT_BUS.get()) == null) {
                throw new GameTestAssertException("import bus not placed at " + side);
            }
        }
        h.setBlock(CONTROLLER, AEBlocks.CONTROLLER.block());
        h.setBlock(CELL, AEBlocks.CREATIVE_ENERGY_CELL.block());
        h.setBlock(DRIVE, AEBlocks.DRIVE.block());
        DriveBlockEntity drive = h.getBlockEntity(DRIVE);
        drive.getInternalInventory().setItemDirect(0, AEItems.ITEM_CELL_64K.stack());
    }

    private IGrid grid(GameTestHelper h) {
        // getGridNode(side) answers only for exposed sides; the main node is the controller itself.
        return h.getBlockEntity(CONTROLLER) instanceof appeng.me.helpers.IGridConnectedBlockEntity c
                ? c.getMainNode().getGrid() : null;
    }

    @Override
    public String waiting(GameTestHelper h) {
        String machines = MekanismRig.waiting(h);
        if (machines != null) {
            return machines;
        }
        IGrid grid = grid(h);
        if (grid == null) {
            return "no ME grid at the controller (" + h.getBlockEntity(CONTROLLER) + ")";
        }
        if (!grid.getEnergyService().isNetworkPowered()) {
            return "ME network not powered: " + grid.size() + " nodes, booting " + grid.getPathingService().isNetworkBooting()
                    + ", stored " + grid.getEnergyService().getStoredPower() + ", cell " + h.getBlockEntity(CELL);
        }
        if (!stored) {
            long in = grid.getStorageService().getInventory().insert(AEItemKey.of(Items.IRON_ORE), ore,
                    Actionable.MODULATE, IActionSource.empty());
            if (in != ore) {
                throw new GameTestAssertException("the ME drive took " + in + " of " + ore + " ore");
            }
            stored = true;
        }
        return null;
    }

    private static Item dust() {
        return BuiltInRegistries.ITEM.get(ResourceLocation.parse("mekanism:dust_iron"));
    }

    @Override
    public long produced(GameTestHelper h) {
        IGrid grid = grid(h);
        return grid == null ? 0 : grid.getStorageService().getCachedInventory().get(AEItemKey.of(dust()));
    }

    @Override
    public void clear(GameTestHelper h) {
        if (previous != null) {
            AEConfig.instance().setChannelModel(previous);
        }
    }
}
