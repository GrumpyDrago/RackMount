package dev.rackmount;

import com.mojang.logging.LogUtils;
import dev.rackmount.client.RackmountClient;
import dev.rackmount.config.RackmountConfig;
import dev.rackmount.content.RackmountBlockEntities;
import dev.rackmount.content.RackmountBlocks;
import dev.rackmount.content.RackmountDataComponents;
import dev.rackmount.content.RackmountItems;
import dev.rackmount.content.RackmountMenus;
import dev.rackmount.packet.RackmountPackets;
import dev.rackmount.world.ControllerEnergy;
import dev.rackmount.world.NetworkEvents;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.slf4j.Logger;

@Mod(Rackmount.MOD_ID)
public final class Rackmount {
    public static final String MOD_ID = "rackmount";
    private static final Logger LOGGER = LogUtils.getLogger();

    public Rackmount(IEventBus modBus, ModContainer container) {
        container.registerConfig(ModConfig.Type.SERVER, RackmountConfig.SPEC);
        modBus.addListener((net.neoforged.fml.event.config.ModConfigEvent.Reloading e) -> {
            if (e.getConfig().getSpec() == RackmountConfig.SPEC) {
                RackmountConfig.markReloaded(); // may be off the main thread: the next server tick applies it
            }
        });
        RackmountBlocks.BLOCKS.register(modBus);
        RackmountBlockEntities.TYPES.register(modBus);
        RackmountDataComponents.COMPONENTS.register(modBus);
        RackmountItems.ITEMS.register(modBus);
        RackmountMenus.MENUS.register(modBus);
        dev.rackmount.content.RackmountRecipes.SERIALIZERS.register(modBus);
        modBus.addListener(Rackmount::registerCapabilities);
        modBus.addListener(RackmountPackets::register);
        RackmountItems.TABS.register(modBus);
        NetworkEvents.register(NeoForge.EVENT_BUS);
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.RegisterCommandsEvent e) ->
                dev.rackmount.command.RackmountCommands.register(e.getDispatcher()));
        if (ModList.get().isLoaded("mekanism")) {
            dev.rackmount.compat.mekanism.MekanismCompat.init(modBus); // only class-loaded with Mekanism (rule 7)
        }
        if (ModList.get().isLoaded("enderio")) {
            dev.rackmount.compat.enderio.EnderIOCompat.init(modBus); // only class-loaded with EnderIO (rule 7)
        }
        if (ModList.get().isLoaded("computercraft")) {
            dev.rackmount.compat.computercraft.ComputerCraftCompat.init(modBus); // only with CC: Tweaked (rule 7)
        }
        // Team mods (Phase 21): FTB Teams first, so a player in both binds a Team Access Card to that team.
        if (ModList.get().isLoaded("ftbteams")) {
            dev.rackmount.compat.ftbteams.FtbTeamsCompat.init(modBus); // only class-loaded with FTB Teams (rule 7)
        }
        if (ModList.get().isLoaded("openpartiesandclaims")) {
            dev.rackmount.compat.openpartiesandclaims.OpenPartiesCompat.init(modBus); // only with OPAC (rule 7)
        }
        if (ModList.get().isLoaded("curios")) {
            dev.rackmount.compat.curios.CuriosCompat.init(modBus); // only class-loaded with Curios (rule 7)
        }
        if (FMLEnvironment.dist == Dist.CLIENT) {
            RackmountClient.register(modBus);
        }
        LOGGER.info("Rackmount loaded");
    }

    /** Energy enters a network through its Controller and its Energy Input Adapters (DESIGN.md §6.2). */
    private static void registerCapabilities(RegisterCapabilitiesEvent event) {
        event.registerBlock(Capabilities.EnergyStorage.BLOCK,
                (level, pos, state, blockEntity, side) -> ControllerEnergy.of(level, pos),
                RackmountBlocks.CONTROLLER.get());
        event.registerBlockEntity(Capabilities.EnergyStorage.BLOCK, RackmountBlockEntities.ENERGY_INPUT_ADAPTER.get(),
                (adapter, side) -> dev.rackmount.world.AdapterEnergy.of(adapter));
        // Interface Adapters: import from the block each one faces (DESIGN.md §14.3).
        event.registerBlockEntity(Capabilities.ItemHandler.BLOCK, RackmountBlockEntities.CABLE.get(), (cable, side) -> {
            var adapter = cable.adapter(side);
            return adapter == null ? null : adapter.itemHandler();
        });
        event.registerBlockEntity(Capabilities.FluidHandler.BLOCK, RackmountBlockEntities.CABLE.get(), (cable, side) -> {
            var adapter = cable.adapter(side);
            return adapter == null ? null : adapter.fluidHandler();
        });
    }
}
