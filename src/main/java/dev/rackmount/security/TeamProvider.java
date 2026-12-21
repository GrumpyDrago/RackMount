package dev.rackmount.security;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;

/**
 * One team mod, as the security rules see it (Phase 21). Implemented in {@code compat/<modid>} and
 * registered with {@link Teams#register} only when that mod is present. Main thread only; works for
 * offline players too (BUILD judges blocks by who placed them).
 */
public interface TeamProvider {

    /** The team mod's id, the first part of a team key. */
    String id();

    /** The (party) team {@code player} is in, if any. A player's own one-person team does not count. */
    Optional<TeamRef> teamOf(MinecraftServer server, UUID player);

    /** The members of team {@code team}; empty if it does not exist (any more). */
    Set<UUID> members(MinecraftServer server, UUID team);
}
