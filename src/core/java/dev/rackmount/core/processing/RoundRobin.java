package dev.rackmount.core.processing;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * Splits a Chain member's outputs among the members its edges lead to (DESIGN.md §7.5): each pick
 * starts after the target chosen last time, so equal targets take turns.
 *
 * @param <P> rack id
 */
public final class RoundRobin<P> {

    private final Map<P, Integer> next = new HashMap<>();

    /**
     * The first target from {@code source}'s turn onwards that {@code takes} accepts, and moves the
     * turn past it. Empty (turn unchanged) if none accepts.
     */
    public Optional<P> pick(P source, List<P> targets, Predicate<P> takes) {
        int n = targets.size();
        if (n == 0) {
            return Optional.empty();
        }
        int start = Math.floorMod(next.getOrDefault(source, 0), n);
        for (int i = 0; i < n; i++) {
            int at = (start + i) % n;
            P target = targets.get(at);
            if (takes.test(target)) {
                next.put(source, at + 1);
                return Optional.of(target);
            }
        }
        return Optional.empty();
    }

    public void forget(P source) {
        next.remove(source);
    }
}
