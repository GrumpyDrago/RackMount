package dev.rackmount.core.security;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * A network's access rules (DESIGN.md §10), immutable. Without a Security Rack the network is
 * {@link #OPEN}: everyone may do everything. With one, its owner may do everything and every other
 * player only what the Access Cards bound to them allow (cards for the same player add up).
 *
 * @param owner  the Security Rack's owner, if it has one
 * @param grants permission masks ({@link Permission#bit()}) per player
 */
public record SecurityPolicy(boolean secured, Optional<UUID> owner, Map<UUID, Integer> grants) {

    public static final SecurityPolicy OPEN = new SecurityPolicy(false, Optional.empty(), Map.of());

    public SecurityPolicy {
        owner = owner == null ? Optional.empty() : owner;
        grants = Map.copyOf(grants);
    }

    /** A secured network. {@code cards}: one (player, mask) pair per card; masks of one player are combined. */
    public static SecurityPolicy secured(Optional<UUID> owner, Iterable<Map.Entry<UUID, Integer>> cards) {
        Map<UUID, Integer> grants = new HashMap<>();
        for (Map.Entry<UUID, Integer> card : cards) {
            grants.merge(card.getKey(), card.getValue() & Permission.ALL, (a, b) -> a | b);
        }
        return new SecurityPolicy(true, owner, grants);
    }

    public boolean allows(UUID player, Permission permission) {
        if (!secured) {
            return true;
        }
        if (player == null) {
            return false;
        }
        if (owner.isPresent() && owner.get().equals(player)) {
            return true;
        }
        return (grants.getOrDefault(player, 0) & permission.bit()) != 0;
    }

    public boolean isOwner(UUID player) {
        return owner.isPresent() && owner.get().equals(player);
    }
}
