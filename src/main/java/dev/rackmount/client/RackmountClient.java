package dev.rackmount.client;

import dev.rackmount.content.RackmountBlocks;
import dev.rackmount.content.RackmountItems;
import dev.rackmount.content.RackmountMenus;
import dev.rackmount.content.block.CableBlock;
import dev.rackmount.core.network.NodeColor;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.Block;
import dev.rackmount.content.RackmountBlockEntities;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import net.neoforged.neoforge.client.event.RegisterColorHandlersEvent;
import net.neoforged.neoforge.client.event.RegisterMenuScreensEvent;

/** Client-only setup. Loaded only on the physical client. */
public final class RackmountClient {

    /** Tint for uncolored cable models: none (the texture's own grey). */
    private static final int NO_TINT = 0xFFFFFFFF;

    private RackmountClient() {
    }

    public static void register(IEventBus modBus) {
        modBus.addListener(RackmountClient::onBlockColors);
        modBus.addListener(RackmountClient::onItemColors);
        modBus.addListener(RackmountClient::onMenuScreens);
        modBus.addListener(RackmountClient::onRenderers);
        WirelessKey.register(modBus);
    }

    private static void onMenuScreens(RegisterMenuScreensEvent event) {
        event.register(RackmountMenus.STORAGE_RACK.get(), StorageRackScreen::new);
        event.register(RackmountMenus.TERMINAL.get(), TerminalScreen::new);
        event.register(RackmountMenus.MACHINE_RACK.get(), MachineRackScreen::new);
        event.register(RackmountMenus.INTERFACE_ADAPTER.get(), InterfaceAdapterScreen::new);
        event.register(RackmountMenus.SECURITY_RACK.get(), SecurityRackScreen::new);
        event.register(RackmountMenus.CONTROLLER.get(), ControllerScreen::new);
        event.register(RackmountMenus.PATTERN_TERMINAL.get(), TerminalScreen::new);
        event.register(RackmountMenus.PATTERN_RACK.get(), ModuleRackScreen::new);
        event.register(RackmountMenus.COMPUTE_RACK.get(), ModuleRackScreen::new);
    }

    /** The racks' faces show what is installed (Phase 23). */
    private static void onRenderers(EntityRenderersEvent.RegisterRenderers event) {
        event.registerBlockEntityRenderer(RackmountBlockEntities.STORAGE_RACK.get(), c -> new RackFaceRenderer<>());
        event.registerBlockEntityRenderer(RackmountBlockEntities.MACHINE_RACK.get(), c -> new RackFaceRenderer<>());
        event.registerBlockEntityRenderer(RackmountBlockEntities.COMPUTE_RACK.get(), c -> new RackFaceRenderer<>());
        event.registerBlockEntityRenderer(RackmountBlockEntities.PATTERN_RACK.get(), c -> new RackFaceRenderer<>());
    }

    static int tint(NodeColor color) {
        if (color == NodeColor.NONE) {
            return NO_TINT;
        }
        return 0xFF000000 | DyeColor.byId(color.ordinal() - 1).getTextureDiffuseColor();
    }

    private static void onBlockColors(RegisterColorHandlersEvent.Block event) {
        Block[] cables = RackmountBlocks.cables().stream().map(d -> (Block) d.get()).toArray(Block[]::new);
        event.register((state, level, pos, tintIndex) ->
                tintIndex == 0 && state.getBlock() instanceof CableBlock cable ? tint(cable.color()) : NO_TINT, cables);
    }

    private static void onItemColors(RegisterColorHandlersEvent.Item event) {
        BlockItem[] items = RackmountItems.CABLES.values().stream().map(d -> d.get()).toArray(BlockItem[]::new);
        event.register((stack, tintIndex) ->
                tintIndex == 0 && stack.getItem() instanceof BlockItem item && item.getBlock() instanceof CableBlock cable
                        ? tint(cable.color()) : NO_TINT, items);
    }
}
