package dev.rackmount.world;

import dev.rackmount.config.RackmountConfig;
import dev.rackmount.packet.ProfilerPayload;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * Server side of the profiler screen (DESIGN.md §16.5): players who have it open get fresh numbers
 * every {@code profilerRefreshTicks}. Main thread only.
 */
public final class Profiler {

    private static final Set<UUID> WATCHERS = new HashSet<>();

    private Profiler() {
    }

    /** {@code /rackmount profiler}: opens the screen and keeps it fresh. */
    public static void open(ServerPlayer player) {
        WATCHERS.add(player.getUUID());
        PacketDistributor.sendToPlayer(player, payload(player.server, true));
    }

    public static void closed(ServerPlayer player) {
        WATCHERS.remove(player.getUUID());
    }

    static void tick(MinecraftServer server) {
        if (WATCHERS.isEmpty() || server.getTickCount() % RackmountConfig.PROFILER_REFRESH_TICKS.get() != 0) {
            return;
        }
        ProfilerPayload payload = null;
        for (UUID id : List.copyOf(WATCHERS)) {
            ServerPlayer player = server.getPlayerList().getPlayer(id);
            if (player == null || !player.hasPermissions(RackmountConfig.ADMIN_PERMISSION_LEVEL.get())
                    || !player.connection.hasChannel(ProfilerPayload.TYPE)) {
                WATCHERS.remove(id);
                continue;
            }
            if (payload == null) {
                payload = payload(server, false);
            }
            PacketDistributor.sendToPlayer(player, payload);
        }
    }

    static void forgetAll() {
        WATCHERS.clear();
    }

    /** The numbers as sent: running networks, busiest (main + network time) first. */
    public static ProfilerPayload payload(MinecraftServer server, boolean open) {
        RuntimeService service = RuntimeService.get(server);
        List<NetworkAdmin.Summary> all = new ArrayList<>(NetworkAdmin.summaries(server));
        all.sort(Comparator.comparingLong((NetworkAdmin.Summary s) -> -(s.mainMeanNanos() + s.ticks().meanNanos())));
        List<ProfilerPayload.Row> rows = new ArrayList<>();
        for (NetworkAdmin.Summary s : all) {
            if (rows.size() >= ProfilerPayload.MAX_ROWS) {
                break;
            }
            rows.add(ProfilerPayload.Row.of(s));
        }
        long[] main = service.mainThreadNanos();
        return new ProfilerPayload(open, main[1], main[0], service.threadCount(), service.queuedTasks(), rows);
    }
}
