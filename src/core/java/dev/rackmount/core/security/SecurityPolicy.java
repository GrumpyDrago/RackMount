package dev.rackmount.core.security;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * A network's access rules (DESIGN.md §10), immutable. Without a Security Rack the network is
 * {@link #OPEN}: everyone may do everything. With one, its owner may do everything and every other
 * player only what the Access Cards bound to them and the Team Access Cards bound to their teams
 * allow (all of a player's cards add up).
 *
 * <p>Teams are opaque keys ({@code "<team mod>:<team id>"}, Phase 21): the policy stores grants per
 * key and never who is in a team. Membership is asked for when a check is made, so joining or
 * leaving a team changes what a player may do at once.
 *
 * @param owner      the Security Rack's owner, if it has one
 * @param grants     permission masks ({@link Permission#bit()}) per player
 * @param teamGrants permission masks per team key
 */
public record SecurityPolicy(boolean secured, Optional<UUID> owner, Map<UUID, Integer> grants,
        Map<String, Integer> teamGrants) {

    public static final SecurityPolicy OPEN = new SecurityPolicy(false, Optional.empty(), Map.of(), Map.of());

    public SecurityPolicy {
        owner = owner == null ? Optional.empty() : owner;
        grants = Map.copyOf(grants);
        teamGrants = Map.copyOf(teamGrants);
    }

    /** A secured network. {@code cards}: one (player, mask) pair per card; masks of one player are combined. */
    public static SecurityPolicy secured(Optional<UUID> owner, Iterable<Map.Entry<UUID, Integer>> cards) {
        return secured(owner, cards, List.of());
    }

    /** A secured network with player cards and team cards (one (team key, mask) pair per card). */
    public static SecurityPolicy secured(Optional<UUID> owner, Iterable<Map.Entry<UUID, Integer>> cards,
            Iterable<Map.Entry<String, Integer>> teamCards) {
        Map<UUID, Integer> grants = new HashMap<>();
        for (Map.Entry<UUID, Integer> card : cards) {
            grants.merge(card.getKey(), card.getValue() & Permission.ALL, (a, b) -> a | b);
        }
        Map<String, Integer> teams = new HashMap<>();
        for (Map.Entry<String, Integer> card : teamCards) {
            teams.merge(card.getKey(), card.getValue() & Permission.ALL, (a, b) -> a | b);
        }
        return new SecurityPolicy(true, owner, grants, teams);
    }

    /** Whether {@code player}, a member of the teams {@code teams} (keys), may do {@code permission}. */
    public boolean allows(UUID player, Set<String> teams, Permission permission) {
        if (!secured) {
            return true;
        }
        if (player == null) {
            return false;
        }
        if (owner.isPresent() && owner.get().equals(player)) {
            return true;
        }
        int mask = grants.getOrDefault(player, 0);
        if (!teamGrants.isEmpty()) {
            for (String team : teams) {
                mask |= teamGrants.getOrDefault(team, 0);
            }
        }
        return (mask & permission.bit()) != 0;
    }

    /** {@link #allows(UUID, Set, Permission)} for a player in no team. */
    public boolean allows(UUID player, Permission permission) {
        return allows(player, Set.of(), permission);
    }

    public boolean isOwner(UUID player) {
        return owner.isPresent() && owner.get().equals(player);
    }
}
