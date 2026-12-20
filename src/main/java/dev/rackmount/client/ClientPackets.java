package dev.rackmount.client;

import dev.rackmount.packet.ProfilerPayload;
import net.minecraft.client.Minecraft;

/** Client-side packet handling that needs client classes. Called only on the physical client. */
public final class ClientPackets {

    private ClientPackets() {
    }

    /** Opens the profiler screen, or refreshes it if it is open. */
    public static void profiler(ProfilerPayload payload) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen instanceof ProfilerScreen open) {
            open.update(payload);
        } else if (payload.open()) {
            mc.setScreen(new ProfilerScreen(payload));
        }
    }
}
