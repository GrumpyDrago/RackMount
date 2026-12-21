package dev.rackmount.security;

import dev.rackmount.config.RackmountConfig;
import dev.rackmount.world.NetworkManager;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;

/**
 * Notices team changes (Phase 21). Permission checks ask for a player's teams each time, so they
 * need nothing; but which placed blocks may join a secured network (BUILD) is judged when the
 * network is rebuilt. Every {@code teamRecheckTicks} this compares the members of each team named by
 * a Team Access Card with the last check, and rebuilds the networks whose teams changed. A server
 * tick task, not a ticking block (rule 4); it does nothing without a team mod. Open Parties and
 * Claims has no team change events, so both team mods are watched this way.
 */
public final class TeamWatch {

    private static Map<String, Set<UUID>> last = new HashMap<>();
    private static long ticks;

    private TeamWatch() {
    }

    /** Server tick (main thread). */
    public static void tick(MinecraftServer server) {
        if (!Teams.any()) {
            return;
        }
        if (++ticks % RackmountConfig.TEAM_RECHECK_TICKS.get() != 0) {
            return;
        }
        check(server);
    }

    /** Compares team members with the last check now; rebuilds networks whose teams changed. */
    public static void check(MinecraftServer server) {
        Map<String, Set<UUID>> current = new HashMap<>();
        for (NetworkManager manager : NetworkManager.all()) {
            if (manager.level().getServer() == server) {
                manager.recheckTeams(last, current);
            }
        }
        last = current;
    }

    /** Server stopped: forget the last check. */
    public static void reset() {
        last = new HashMap<>();
        ticks = 0;
    }
}
