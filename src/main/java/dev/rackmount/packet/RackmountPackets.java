package dev.rackmount.packet;

import dev.rackmount.content.menu.ControllerMenu;
import dev.rackmount.content.menu.TerminalMenu;
import dev.rackmount.data.ServerTypes;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

/**
 * Packet registration. Handlers run on the main thread (the registrar default). Server handlers act
 * only on the Terminal the player has open, with the container id the packet names; everything
 * else is ignored.
 */
public final class RackmountPackets {

    private static final String VERSION = "3";

    private RackmountPackets() {
    }

    public static void register(RegisterPayloadHandlersEvent event) {
        PayloadRegistrar registrar = event.registrar(VERSION);
        registrar.playToClient(TerminalContentsPayload.TYPE, TerminalContentsPayload.STREAM_CODEC, (payload, context) -> {
            TerminalMenu menu = openTerminal(context.player(), payload.containerId());
            if (menu != null) {
                menu.applyContents(payload);
            }
        });
        registrar.playToServer(TerminalExtractPayload.TYPE, TerminalExtractPayload.STREAM_CODEC, (payload, context) -> {
            TerminalMenu menu = openTerminal(context.player(), payload.containerId());
            if (menu != null && menu.session() != null) {
                menu.session().extract(payload.key(), payload.amount(), payload.toInventory());
            }
        });
        registrar.playToServer(TerminalFillPayload.TYPE, TerminalFillPayload.STREAM_CODEC, (payload, context) -> {
            TerminalMenu menu = openTerminal(context.player(), payload.containerId());
            if (menu != null && menu.session() != null) {
                menu.session().fill(payload.key());
            }
        });
        registerMachines(registrar);
    }

    private static void registerMachines(PayloadRegistrar registrar) {
        registrar.playToClient(GroupsPayload.TYPE, GroupsPayload.STREAM_CODEC, (payload, context) -> {
            if (context.player() != null && context.player().containerMenu instanceof ControllerMenu menu
                    && menu.containerId == payload.containerId()) {
                menu.applyView(payload);
            }
        });
        registrar.playToServer(GroupEditPayload.TYPE, GroupEditPayload.STREAM_CODEC, (payload, context) -> {
            if (context.player() instanceof ServerPlayer player && player.containerMenu instanceof ControllerMenu menu
                    && menu.containerId == payload.containerId()) {
                menu.edit(player, payload);
            }
        });
        registrar.playToServer(InterfaceStockPayload.TYPE, InterfaceStockPayload.STREAM_CODEC, (payload, context) -> {
            if (context.player() instanceof ServerPlayer player
                    && player.containerMenu instanceof dev.rackmount.content.menu.InterfaceRackMenu menu
                    && menu.containerId == payload.containerId()) {
                menu.edit(payload);
            }
        });
        registrar.playToClient(ServerTypesPayload.TYPE, ServerTypesPayload.STREAM_CODEC,
                (payload, context) -> ServerTypes.setClient(payload.types()));
    }

    private static TerminalMenu openTerminal(Player player, int containerId) {
        return player != null && player.containerMenu instanceof TerminalMenu menu && menu.containerId == containerId
                ? menu : null;
    }
}
