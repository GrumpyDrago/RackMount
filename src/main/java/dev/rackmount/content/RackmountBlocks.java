package dev.rackmount.content;

import dev.rackmount.Rackmount;
import dev.rackmount.content.block.CableBlock;
import dev.rackmount.content.block.ControllerBlock;
import dev.rackmount.content.block.LoadBankRackBlock;
import dev.rackmount.content.block.StorageRackBlock;
import dev.rackmount.content.block.TerminalBlock;
import dev.rackmount.content.block.UpsRackBlock;
import dev.rackmount.content.block.SwitchRackBlock;
import dev.rackmount.core.network.NodeColor;
import java.util.Collection;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.MapColor;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * Block registration. Hardness and sounds are registration-time constants, not gameplay balance
 * (see the Decision Log).
 */
public final class RackmountBlocks {

    public static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks(Rackmount.MOD_ID);

    public static final DeferredBlock<ControllerBlock> CONTROLLER = BLOCKS.registerBlock("controller",
            ControllerBlock::new, machine());

    public static final DeferredBlock<SwitchRackBlock> SWITCH_RACK = BLOCKS.registerBlock("switch_rack",
            SwitchRackBlock::new, machine());

    public static final DeferredBlock<UpsRackBlock> UPS_RACK = BLOCKS.registerBlock("ups_rack",
            UpsRackBlock::new, machine());

    /** Creative-only test load (no recipe). */
    public static final DeferredBlock<LoadBankRackBlock> LOAD_BANK_RACK = BLOCKS.registerBlock("load_bank_rack",
            LoadBankRackBlock::new, machine());

    public static final DeferredBlock<StorageRackBlock> STORAGE_RACK = BLOCKS.registerBlock("storage_rack",
            StorageRackBlock::new, machine());

    public static final DeferredBlock<TerminalBlock> TERMINAL = BLOCKS.registerBlock("terminal",
            p -> new TerminalBlock(false, p), machine());

    public static final DeferredBlock<dev.rackmount.content.block.MachineRackBlock> MACHINE_RACK =
            BLOCKS.registerBlock("machine_rack", dev.rackmount.content.block.MachineRackBlock::new, machine());

    public static final DeferredBlock<dev.rackmount.content.block.SecurityRackBlock> SECURITY_RACK =
            BLOCKS.registerBlock("security_rack", dev.rackmount.content.block.SecurityRackBlock::new, machine());

    public static final DeferredBlock<dev.rackmount.content.block.EnergyInputAdapterBlock> ENERGY_INPUT_ADAPTER =
            BLOCKS.registerBlock("energy_input_adapter", dev.rackmount.content.block.EnergyInputAdapterBlock::new, machine());

    public static final DeferredBlock<dev.rackmount.content.block.AccessPointRackBlock> ACCESS_POINT_RACK =
            BLOCKS.registerBlock("access_point_rack", dev.rackmount.content.block.AccessPointRackBlock::new, machine());

    public static final DeferredBlock<dev.rackmount.content.block.ModuleRackBlock> PATTERN_RACK =
            BLOCKS.registerBlock("pattern_rack", p -> new dev.rackmount.content.block.ModuleRackBlock(
                    dev.rackmount.content.menu.ModuleRackMenu.Kind.PATTERN, p), machine());

    public static final DeferredBlock<dev.rackmount.content.block.ModuleRackBlock> COMPUTE_RACK =
            BLOCKS.registerBlock("compute_rack", p -> new dev.rackmount.content.block.ModuleRackBlock(
                    dev.rackmount.content.menu.ModuleRackMenu.Kind.COMPUTE, p), machine());

    /** A Terminal with pattern encoding (DESIGN.md §3.1, §9.1). */
    public static final DeferredBlock<TerminalBlock> PATTERN_TERMINAL = BLOCKS.registerBlock("pattern_terminal",
            p -> new TerminalBlock(true, p), machine());

    /** "cable" (uncolored) and "&lt;dye&gt;_cable" for the 16 colors. */
    public static final Map<NodeColor, DeferredBlock<CableBlock>> CABLES = new EnumMap<>(NodeColor.class);

    static {
        for (NodeColor color : NodeColor.values()) {
            CABLES.put(color, BLOCKS.registerBlock(cableName(color), p -> new CableBlock(color, p),
                    BlockBehaviour.Properties.of().mapColor(MapColor.METAL).strength(0.5f)
                            .sound(SoundType.METAL).noOcclusion()));
        }
        // NodeColor mirrors DyeColor's order; fail fast if Minecraft ever changes it.
        for (DyeColor dye : DyeColor.values()) {
            if (!NodeColor.values()[dye.getId() + 1].name().equals(dye.name())) {
                throw new IllegalStateException("NodeColor no longer matches DyeColor at " + dye);
            }
        }
    }

    private RackmountBlocks() {
    }

    public static String cableName(NodeColor color) {
        return color == NodeColor.NONE ? "cable" : color.name().toLowerCase(Locale.ROOT) + "_cable";
    }

    public static NodeColor nodeColor(DyeColor dye) {
        return NodeColor.values()[dye.getId() + 1];
    }

    public static CableBlock cable(NodeColor color) {
        return CABLES.get(color).get();
    }

    public static Collection<DeferredBlock<CableBlock>> cables() {
        return CABLES.values();
    }

    private static BlockBehaviour.Properties machine() {
        return BlockBehaviour.Properties.of().mapColor(MapColor.METAL).strength(3.5f)
                .sound(SoundType.METAL).requiresCorrectToolForDrops();
    }
}
