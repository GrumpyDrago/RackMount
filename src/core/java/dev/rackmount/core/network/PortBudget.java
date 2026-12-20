package dev.rackmount.core.network;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Network capacity in ports (DESIGN.md §5).
 *
 * <p>Capacity = base ports + ports per switch × min(switches, max switches). Switch Racks beyond the
 * maximum add nothing. If consumers need more than the capacity, they are disabled lowest priority
 * first, and among equal priority the most recently added first, until the rest fit.
 */
public final class PortBudget {

    /** Port numbers from config (CLAUDE.md rule 8). */
    public record Config(int basePorts, int portsPerSwitch, int maxSwitches) {
        public Config {
            if (basePorts < 0 || portsPerSwitch < 0 || maxSwitches < 0) {
                throw new IllegalArgumentException("port settings must be >= 0");
            }
        }
    }

    /**
     * Something that uses ports.
     *
     * @param id       identifies the consumer to the caller
     * @param cost     ports used (DESIGN.md §3.1)
     * @param priority 0–9 rack priority; higher stays enabled longer
     * @param addedAt  when it joined the network; larger means more recent
     */
    public record Consumer<T>(T id, int cost, int priority, long addedAt) {
        public Consumer {
            Objects.requireNonNull(id, "id");
            if (cost < 0) {
                throw new IllegalArgumentException("cost must be >= 0: " + cost);
            }
        }
    }

    /** Result of an allocation. */
    public record Allocation<T>(long capacity, long used, int switchesCounted, int switchesIgnored,
                                Set<T> enabled, Set<T> disabled) {
        public boolean isEnabled(T id) {
            return enabled.contains(id);
        }
    }

    private PortBudget() {
    }

    public static long capacity(Config config, int switchCount) {
        int counted = Math.min(Math.max(switchCount, 0), config.maxSwitches());
        return config.basePorts() + (long) config.portsPerSwitch() * counted;
    }

    public static <T> Allocation<T> allocate(Config config, int switchCount, List<Consumer<T>> consumers) {
        int counted = Math.min(Math.max(switchCount, 0), config.maxSwitches());
        long capacity = capacity(config, switchCount);

        // Keep the most important first: highest priority, then oldest.
        List<Consumer<T>> order = new ArrayList<>(consumers);
        order.sort(Comparator.<Consumer<T>>comparingInt(c -> c.priority()).reversed()
                .thenComparingLong(Consumer::addedAt));

        long used = 0;
        Set<T> enabled = new LinkedHashSet<>();
        Set<T> disabled = new LinkedHashSet<>();
        boolean full = false;
        for (Consumer<T> c : order) {
            // Once one consumer does not fit, everything less important is disabled too, so a
            // cheap low-priority rack never takes a port ahead of a more important one.
            if (!full && used + c.cost() <= capacity) {
                used += c.cost();
                enabled.add(c.id());
            } else {
                full = true;
                disabled.add(c.id());
            }
        }
        return new Allocation<>(capacity, used, counted, Math.max(switchCount, 0) - counted,
                Set.copyOf(enabled), Set.copyOf(disabled));
    }
}
