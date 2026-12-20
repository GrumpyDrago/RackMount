package dev.rackmount.core.runtime;

/**
 * One network's tick statistics as its thread last published them (DESIGN.md §7.4, the profiler).
 *
 * @param ticksRun     ticks run since the network started
 * @param ticksDropped missed ticks not run because the network fell more than
 *                     {@code maxCatchUpTicks} behind
 * @param lastTick     last game tick the network caught up to
 * @param meanNanos    mean time of one tick over the last {@value #WINDOW} ticks run
 * @param peakNanos    longest tick over the last {@value #WINDOW} ticks run
 */
public record TickStats(long ticksRun, long ticksDropped, long lastTick, long meanNanos, long peakNanos) {

    /** Ticks the mean and the peak are taken over. */
    public static final int WINDOW = 100;

    /** Before the first tick. */
    public static final TickStats NONE = new TickStats(0, 0, 0, 0, 0);
}
