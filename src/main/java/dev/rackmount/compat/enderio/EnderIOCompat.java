package dev.rackmount.compat.enderio;

import dev.rackmount.Rackmount;
import dev.rackmount.processing.MachineHandlers;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.RegisterGameTestsEvent;

/**
 * EnderIO compat (DESIGN.md §12, CLAUDE.md rule 7): Machine Servers for the SAG Mill, Alloy Smelter
 * and Vat. Only class-loaded when EnderIO is present: {@link Rackmount} calls {@link #init} behind a
 * {@code ModList} check, and nothing else names a class of this package. EnderIO's conduits need
 * nothing here: they use the same capabilities as Interface Adapters and the Controller.
 */
public final class EnderIOCompat {

    public static final String MOD_ID = "enderio";

    private EnderIOCompat() {
    }

    public static void init(IEventBus modBus) {
        MachineHandlers.register(id("enderio/sag_milling"), new EnderIOHandlers.SagMilling());
        MachineHandlers.register(id("enderio/alloy_smelting"), new EnderIOHandlers.AlloySmelting());
        MachineHandlers.register(id("enderio/fermenting"), new EnderIOHandlers.Fermenting());
        MachineHandlers.register(id("enderio/slicing"), new EnderIOHandlers.Slicing());
        modBus.addListener(EnderIOCompat::registerGameTests);
    }

    private static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath(Rackmount.MOD_ID, path);
    }

    private static void registerGameTests(RegisterGameTestsEvent event) {
        event.register(EnderIOGameTests.class);
        event.register(SlicerGameTests.class);
    }
}
