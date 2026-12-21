package dev.rackmount.compat.mekanism;

import dev.rackmount.Rackmount;
import dev.rackmount.content.RackmountBlockEntities;
import dev.rackmount.processing.MachineHandlers;
import dev.rackmount.storage.ChemicalBridge;
import mekanism.api.chemical.IChemicalHandler;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.capabilities.BlockCapability;
import net.neoforged.neoforge.capabilities.ItemCapability;
import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent;
import net.neoforged.neoforge.event.RegisterGameTestsEvent;

/**
 * Mekanism compat (DESIGN.md §12, CLAUDE.md rule 7). Only class-loaded when Mekanism is present:
 * {@link Rackmount} calls {@link #init} behind a {@code ModList} check, and nothing else names a
 * class of this package.
 */
public final class MekanismCompat {

    public static final String MOD_ID = "mekanism";

    /**
     * Mekanism's chemical handler capabilities. They are not in its API jar; capabilities are cached
     * by name and type, so creating them here gives the very same objects Mekanism uses.
     */
    static final BlockCapability<IChemicalHandler, net.minecraft.core.Direction> CHEMICAL_BLOCK =
            BlockCapability.createSided(ResourceLocation.fromNamespaceAndPath(MOD_ID, "chemical_handler"), IChemicalHandler.class);
    static final ItemCapability<IChemicalHandler, Void> CHEMICAL_ITEM =
            ItemCapability.createVoid(ResourceLocation.fromNamespaceAndPath(MOD_ID, "chemical_handler"), IChemicalHandler.class);

    private MekanismCompat() {
    }

    public static void init(IEventBus modBus) {
        ChemicalBridge.install(new MekanismChemicalBridge());
        MachineHandlers.register(id("mekanism/item_to_item"), new MekanismHandlers.ItemToItem());
        MachineHandlers.register(id("mekanism/item_chemical_to_item"), new MekanismHandlers.ItemChemicalToItem());
        MachineHandlers.register(id("mekanism/combining"), new MekanismHandlers.Combining());
        MachineHandlers.register(id("mekanism/sawing"), new MekanismHandlers.Sawing());
        modBus.addListener(MekanismCompat::registerCapabilities);
        modBus.addListener(MekanismCompat::registerGameTests);
    }

    private static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath(Rackmount.MOD_ID, path);
    }

    /** Interface Adapters: chemical import from the faced block, like fluids (DESIGN.md §14.3). */
    private static void registerCapabilities(RegisterCapabilitiesEvent event) {
        event.registerBlockEntity(CHEMICAL_BLOCK, RackmountBlockEntities.CABLE.get(), (cable, side) -> {
            var adapter = cable.adapter(side);
            return adapter == null ? null : new InterfaceChemicalHandler(adapter);
        });
    }

    private static void registerGameTests(RegisterGameTestsEvent event) {
        event.register(MekanismGameTests.class);
        event.register(MekanismFactoryGameTests.class);
    }
}
