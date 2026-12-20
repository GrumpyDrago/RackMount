package dev.rackmount.gametest;

import java.util.List;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.network.registration.ChannelAttributes;

/**
 * Mock players in GameTests never negotiated mod channels, and sending on a channel a connection
 * does not have throws. This allows the channels the tests' screens use, plus those other loaded
 * mods send to every player (Mekanism resets each client when any player logs out; Jade pings
 * each player that logs in, so those channels are added before anyone hears of the login).
 */
public final class MockPlayers {

    private static final List<ResourceLocation> OTHER_MODS = List.of(
            ResourceLocation.fromNamespaceAndPath("mekanism", "reset_client"),
            ResourceLocation.fromNamespaceAndPath("jade", "server_ping_v1"));

    private MockPlayers() {
    }

    /**
     * In the GameTest server only: gives each mock player (no real connection) the other mods'
     * channels as it logs in. Real players are never touched (they negotiate their channels).
     */
    public static void register(IEventBus gameBus) {
        gameBus.addListener(EventPriority.HIGHEST, (PlayerEvent.PlayerLoggedInEvent e) -> {
            if (e.getEntity() instanceof ServerPlayer p
                    && p.connection.getConnection().channel() instanceof io.netty.channel.embedded.EmbeddedChannel
                    && "test-mock-player".equals(p.getGameProfile().getName())) {
                ChannelAttributes.getOrCreateAdHocChannels(p.connection.getConnection()).addAll(OTHER_MODS);
            }
        });
    }

    public static void allow(ServerPlayer p, List<ResourceLocation> channels) {
        var adHoc = ChannelAttributes.getOrCreateAdHocChannels(p.connection.getConnection());
        adHoc.addAll(channels);
        adHoc.addAll(OTHER_MODS);
    }
}
