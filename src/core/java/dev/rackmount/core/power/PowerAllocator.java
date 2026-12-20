package dev.rackmount.core.power;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Decides which racks run this tick (DESIGN.md §6.4).
 *
 * <p>Infrastructure (the Controller and Switch Racks) is all or nothing: if the pool cannot pay
 * its draw, the whole network has no power. Otherwise racks are kept in order of importance —
 * critical before non-critical, then higher priority, then the oldest — while the remaining energy
 * pays their draw. The order is strict, as for ports (§5): once a rack does not fit, every less
 * important rack is off too, even a cheaper one that would fit.
 *
 * <p>A rack that may not restart yet (see {@link NetworkPower}) keeps its place in the order: its
 * draw is set aside so less important racks cannot take that energy, but it is not powered.
 */
public final class PowerAllocator {

    /** A rack that draws power. */
    public record Consumer<T>(T id, long draw, int priority, boolean critical, long addedAt) {
        public Consumer {
            Objects.requireNonNull(id, "id");
            if (draw < 0) {
                throw new IllegalArgumentException("draw must be >= 0: " + draw);
            }
        }
    }

    /**
     * The result for one tick.
     *
     * @param online  whether the infrastructure is powered; if not, nothing is
     * @param draw    energy to take from the pool this tick
     * @param powered racks that run this tick
     */
    public record Plan<T>(boolean online, long draw, Set<T> powered) {
        public boolean isPowered(T id) {
            return online && powered.contains(id);
        }
    }

    /** Most important first: critical, then higher priority, then oldest. */
    public static <T> Comparator<Consumer<T>> importance() {
        return Comparator.<Consumer<T>, Boolean>comparing(Consumer::critical).reversed()
                .thenComparing(Comparator.<Consumer<T>>comparingInt(Consumer::priority).reversed())
                .thenComparingLong(Consumer::addedAt);
    }

    private PowerAllocator() {
    }

    /**
     * @param available        energy in the pool
     * @param infrastructure   draw of the Controller and Switch Racks
     * @param consumers        racks that want power (already allowed by ports)
     * @param mayStart         false for a rack that is off and may not restart yet
     */
    public static <T> Plan<T> plan(long available, long infrastructure, List<Consumer<T>> consumers,
                                   Predicate<T> mayStart) {
        if (available < 0 || infrastructure < 0) {
            throw new IllegalArgumentException("energy must be >= 0");
        }
        if (available < infrastructure) {
            return new Plan<>(false, 0, Set.of());
        }
        List<Consumer<T>> order = new ArrayList<>(consumers);
        order.sort(importance());
        long budget = available - infrastructure;
        long draw = infrastructure;
        Set<T> powered = new LinkedHashSet<>();
        for (Consumer<T> c : order) {
            if (c.draw() > budget) {
                break; // strict: nothing less important runs
            }
            budget -= c.draw();
            if (mayStart.test(c.id())) {
                powered.add(c.id());
                draw += c.draw();
            }
        }
        return new Plan<>(true, draw, Set.copyOf(powered));
    }
}
