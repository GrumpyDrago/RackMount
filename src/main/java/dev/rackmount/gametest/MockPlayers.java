package dev.rackmount.gametest;

import java.util.List;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.registration.ChannelAttributes;

/**
 * Mock players in GameTests never negotiated mod channels, and sending on a channel a connection
 * does not have throws. This allows the channels the tests' screens use, plus those other loaded
 * mods send to every player (Mekanism resets each client when any player logs out).
 */
public final class MockPlayers {

    private static final List<ResourceLocation> OTHER_MODS = List.of(
            ResourceLocation.fromNamespaceAndPath("mekanism", "reset_client"));

    private MockPlayers() {
    }

    public static void allow(ServerPlayer p, List<ResourceLocation> channels) {
        var adHoc = ChannelAttributes.getOrCreateAdHocChannels(p.connection.getConnection());
        adHoc.addAll(channels);
        adHoc.addAll(OTHER_MODS);
    }
}
