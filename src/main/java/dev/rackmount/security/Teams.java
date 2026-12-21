package dev.rackmount.security;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.server.MinecraftServer;

/**
 * The team mods present (Phase 21): FTB Teams and Open Parties and Claims register a {@link
 * TeamProvider} from their compat package. With none, Team Access Cards cannot be bound and grant
 * nothing. Main thread only.
 */
public final class Teams {

    private static final List<TeamProvider> PROVIDERS = new CopyOnWriteArrayList<>();

    private Teams() {
    }

    /** Called by compat at mod construction; the order is the order {@link #teamToBind} tries them in. */
    public static void register(TeamProvider provider) {
        PROVIDERS.add(provider);
    }

    public static boolean any() {
        return !PROVIDERS.isEmpty();
    }

    /** The team keys of every team {@code player} is in, across team mods. */
    public static Set<String> keysOf(MinecraftServer server, UUID player) {
        if (PROVIDERS.isEmpty() || player == null) {
            return Set.of();
        }
        Set<String> keys = new HashSet<>();
        for (TeamProvider provider : PROVIDERS) {
            provider.teamOf(server, player).ifPresent(team -> keys.add(team.key()));
        }
        return keys;
    }

    /** The team a Team Access Card used by {@code player} binds to: the first team mod's team they are in. */
    public static Optional<TeamRef> teamToBind(MinecraftServer server, UUID player) {
        for (TeamProvider provider : PROVIDERS) {
            Optional<TeamRef> team = provider.teamOf(server, player);
            if (team.isPresent()) {
                return team;
            }
        }
        return Optional.empty();
    }

    /** The members of the team with key {@code key}; empty if its team mod is gone or the team no longer exists. */
    public static Set<UUID> members(MinecraftServer server, String key) {
        int colon = key.indexOf(':');
        if (colon < 0) {
            return Set.of();
        }
        String provider = key.substring(0, colon);
        UUID id;
        try {
            id = UUID.fromString(key.substring(colon + 1));
        } catch (IllegalArgumentException e) {
            return Set.of();
        }
        for (TeamProvider p : PROVIDERS) {
            if (p.id().equals(provider)) {
                return p.members(server, id);
            }
        }
        return Set.of();
    }

    /** Tests only: registers {@code provider} and returns a handle that removes it again. */
    public static Runnable registerForTest(TeamProvider provider) {
        PROVIDERS.add(0, provider);
        return () -> PROVIDERS.remove(provider);
    }
}
