package dev.rackmount.core.network;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Debounces and coalesces topology rebuild requests (DESIGN.md §4).
 *
 * <p>Requests collect into one batch. The batch is due {@code debounceTicks} after the most recent
 * request, but never later than {@code maxDelayTicks} after the first one, so continuous building
 * cannot postpone a rebuild forever. Placing 20 cables in one tick gives one batch.
 *
 * @param <P> position type
 */
public final class RebuildScheduler<P> {

    private final int debounceTicks;
    private final int maxDelayTicks;
    private final Set<P> pending = new LinkedHashSet<>();
    private long firstRequest;
    private long lastRequest;

    public RebuildScheduler(int debounceTicks, int maxDelayTicks) {
        if (debounceTicks < 0 || maxDelayTicks < debounceTicks) {
            throw new IllegalArgumentException("need 0 <= debounceTicks <= maxDelayTicks");
        }
        this.debounceTicks = debounceTicks;
        this.maxDelayTicks = maxDelayTicks;
    }

    public void request(P pos, long tick) {
        if (pending.isEmpty()) {
            firstRequest = tick;
        }
        pending.add(pos);
        lastRequest = tick;
    }

    public boolean hasPending() {
        return !pending.isEmpty();
    }

    /** Returns the batch if it is due at {@code tick} (and clears it), otherwise an empty set. */
    public Set<P> poll(long tick) {
        if (pending.isEmpty()) {
            return Set.of();
        }
        boolean quiet = tick - lastRequest >= debounceTicks;
        boolean overdue = tick - firstRequest >= maxDelayTicks;
        if (!quiet && !overdue) {
            return Set.of();
        }
        Set<P> batch = Set.copyOf(pending);
        pending.clear();
        return batch;
    }
}
