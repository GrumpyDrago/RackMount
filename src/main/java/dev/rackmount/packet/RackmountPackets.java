package dev.rackmount.packet;

import dev.rackmount.content.menu.TerminalMenu;
import net.minecraft.world.entity.player.Player;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

/**
 * Packet registration. Handlers run on the main thread (the registrar default). Server handlers act
 * only on the Terminal the player has open, with the container id the packet names; everything
 * else is ignored.
 */
public final class RackmountPackets {

    private static final String VERSION = "1";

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
    }

    private static TerminalMenu openTerminal(Player player, int containerId) {
        return player != null && player.containerMenu instanceof TerminalMenu menu && menu.containerId == containerId
                ? menu : null;
    }
}
