package dev.rackmount.core.power;

import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The two lock-free channels between the main thread and a network's {@link NetworkPower}
 * (CLAUDE.md rule 2): energy in, snapshots out.
 *
 * <p>Energy goes into {@link #inbox()} and is taken at the start of the network's next tick, so
 * energy given before tick N is always there when tick N runs, even if the network thread is late
 * and runs several ticks at once (a queued command could arrive after its tick).
 */
public final class PowerLink<P> {

    private final AtomicLong inbox = new AtomicLong();
    private final AtomicReference<PowerSnapshot<P>> gauge = new AtomicReference<>();

    /** Any thread: hand energy to the network. */
    public void send(long energy) {
        if (energy < 0) {
            throw new IllegalArgumentException("energy must be >= 0: " + energy);
        }
        if (energy > 0) {
            inbox.addAndGet(energy);
        }
    }

    /** Latest published snapshot; null before the network was created. */
    public PowerSnapshot<P> snapshot() {
        return gauge.get();
    }

    AtomicLong inbox() {
        return inbox;
    }

    void publish(PowerSnapshot<P> snapshot) {
        gauge.set(snapshot);
    }
}