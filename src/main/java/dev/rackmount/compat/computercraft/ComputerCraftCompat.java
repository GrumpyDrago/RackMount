package dev.rackmount.compat.computercraft;

import dan200.computercraft.api.peripheral.PeripheralCapability;
import dev.rackmount.Rackmount;
import dev.rackmount.content.RackmountBlockEntities;
import net.minecraft.server.level.ServerLevel;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent;
import net.neoforged.neoforge.event.RegisterGameTestsEvent;

/**
 * CC: Tweaked compat (DESIGN.md §12, CLAUDE.md rule 7). Only class-loaded when CC: Tweaked is
 * present: {@link Rackmount} calls {@link #init} behind a {@code ModList} check, and nothing else
 * names a class of this package.
 *
 * <p>Terminals (and Pattern Terminals) are {@code rackmount_terminal} peripherals: storage, status
 * and autocrafting of their network. Machine Racks are {@code rackmount_machine_rack} peripherals:
 * their status and settings. Everything goes through {@link dev.rackmount.world.ComputerAccess}.
 */
public final class ComputerCraftCompat {

    public static final String MOD_ID = "computercraft";

    private ComputerCraftCompat() {
    }

    public static void init(IEventBus modBus) {
        modBus.addListener(ComputerCraftCompat::registerCapabilities);
        modBus.addListener(ComputerCraftCompat::registerGameTests);
    }

    private static void registerCapabilities(RegisterCapabilitiesEvent event) {
        event.registerBlockEntity(PeripheralCapability.get(), RackmountBlockEntities.TERMINAL.get(), (terminal, side) ->
                terminal.getLevel() instanceof ServerLevel level ? new TerminalPeripheral(level, terminal.getBlockPos()) : null);
        event.registerBlockEntity(PeripheralCapability.get(), RackmountBlockEntities.MACHINE_RACK.get(), (rack, side) ->
                rack.getLevel() instanceof ServerLevel level ? new MachineRackPeripheral(level, rack.getBlockPos()) : null);
    }

    private static void registerGameTests(RegisterGameTestsEvent event) {
        event.register(ComputerCraftGameTests.class);
    }
}
