package dev.rackmount.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.rackmount.packet.OpenWirelessPayload;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.settings.KeyConflictContext;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * The Open Wireless Terminal key (Phase 20): opens a worn (Curios) or carried Wireless Terminal.
 * Unbound by default, like other mods' terminal keys, so it takes no key another mod uses; set it
 * under Controls → Rackmount. The server picks the terminal and checks range and permissions.
 */
public final class WirelessKey {

    public static final KeyMapping OPEN = new KeyMapping("key.rackmount.open_wireless", KeyConflictContext.IN_GAME,
            InputConstants.UNKNOWN, "key.categories.rackmount");

    private WirelessKey() {
    }

    static void register(IEventBus modBus) {
        modBus.addListener((RegisterKeyMappingsEvent event) -> event.register(OPEN));
        NeoForge.EVENT_BUS.addListener((ClientTickEvent.Post event) -> {
            Minecraft mc = Minecraft.getInstance();
            while (OPEN.consumeClick()) {
                if (mc.player != null && mc.screen == null) {
                    PacketDistributor.sendToServer(new OpenWirelessPayload());
                }
            }
        });
    }
}
