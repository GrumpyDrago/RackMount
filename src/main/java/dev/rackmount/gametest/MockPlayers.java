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
 * each player that logs in; EnderIO sends its soul data with the datapack sync, which comes before
 * the login event, so the channels are added at whichever comes first; Curios too).
 */
public final class MockPlayers {

    private static final List<ResourceLocation> OTHER_MODS = List.of(
            ResourceLocation.fromNamespaceAndPath("mekanism", "reset_client"),
            ResourceLocation.fromNamespaceAndPath("mekanism", "player_data"), // when mock players see each other
            ResourceLocation.fromNamespaceAndPath("jade", "server_ping_v1"),
            // Every clientbound EnderIO 8.2 payload: some go out with the datapack sync, others to
            // all players when travel anchors, capacitor banks or conduits change.
            eio("powered_spawner_soul"), eio("soul_engine_soul"), eio("farm_soul"), eio("solar_soul"),
            eio("sync_travel_data"), eio("add_travel_target"), eio("remove_travel_target"),
            eio("sync_capacitor_bank"), eio("remove_capacitor_bank"), eio("conduit_list"), eio("conduit_extra_gui_data"),
            // Every clientbound Curios 9.6 payload: slot data goes out with the datapack sync, the rest
            // as worn items change.
            curios("sync_data"), curios("set_icons"), curios("sync_curios"), curios("sync_stack"), curios("grabbed_item"),
            curios("sync_modifiers"), curios("sync_render"), curios("sync_active"), curios("break"),
            curios("server_page"), curios("quick_move"));

    private static ResourceLocation curios(String path) {
        return ResourceLocation.fromNamespaceAndPath("curios", path);
    }

    private static ResourceLocation eio(String path) {
        return ResourceLocation.fromNamespaceAndPath("enderio", path);
    }

    private MockPlayers() {
    }

    /**
     * In the GameTest server only: gives each mock player (no real connection) the other mods'
     * channels as it logs in. Real players are never touched (they negotiate their channels).
     */
    public static void register(IEventBus gameBus) {
        gameBus.addListener(EventPriority.HIGHEST, (net.neoforged.neoforge.event.OnDatapackSyncEvent e) -> {
            if (e.getPlayer() != null) {
                allowOtherMods(e.getPlayer());
            }
        });
        gameBus.addListener(EventPriority.HIGHEST, (PlayerEvent.PlayerLoggedInEvent e) -> {
            if (e.getEntity() instanceof ServerPlayer p) {
                allowOtherMods(p);
            }
        });
    }

    private static void allowOtherMods(ServerPlayer p) {
        if (p.connection.getConnection().channel() instanceof io.netty.channel.embedded.EmbeddedChannel
                && "test-mock-player".equals(p.getGameProfile().getName())) {
            ChannelAttributes.getOrCreateAdHocChannels(p.connection.getConnection()).addAll(OTHER_MODS);
        }
    }

    public static void allow(ServerPlayer p, List<ResourceLocation> channels) {
        var adHoc = ChannelAttributes.getOrCreateAdHocChannels(p.connection.getConnection());
        adHoc.addAll(channels);
        adHoc.addAll(OTHER_MODS);
    }
}
