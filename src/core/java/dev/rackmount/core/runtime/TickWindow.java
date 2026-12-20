package dev.rackmount.core.runtime;

/**
 * Times of the last {@value TickStats#WINDOW} ticks, for the profiler. Not thread-safe: one thread
 * records and reads it (a network's thread, or the main thread for its own work).
 */
public final class TickWindow {

    private final long[] nanos = new long[TickStats.WINDOW];
    private int index;
    private int count;

    public void record(long tickNanos) {
        nanos[index] = Math.max(0, tickNanos);
        index = (index + 1) % nanos.length;
        count = Math.min(count + 1, nanos.length);
    }

    public long mean() {
        long sum = 0;
        for (int i = 0; i < count; i++) {
            sum += nanos[i];
        }
        return count == 0 ? 0 : sum / count;
    }

    public long peak() {
        long max = 0;
        for (int i = 0; i < count; i++) {
            max = Math.max(max, nanos[i]);
        }
        return max;
    }
}
