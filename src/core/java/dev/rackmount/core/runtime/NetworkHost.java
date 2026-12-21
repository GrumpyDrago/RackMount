package dev.rackmount.core.runtime;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Handle to one network running on its pinned worker. The state object is reachable only from
 * tasks running on that worker (CLAUDE.md rule 2); other threads hold only this handle.
 *
 * @param <S> the network state type
 */
public final class NetworkHost<S> {

    private final long id;
    final Worker worker;
    final S state;

    // Tick coalescing: the main thread raises the target; at most one tick task is queued at a time.
    final AtomicLong targetTick;
    final AtomicBoolean tickQueued = new AtomicBoolean();

    // Owned by the worker.
    long lastTick;
    long ticksRun;
    long ticksDropped;
    /** Time of each of the last ticks (ns). */
    private final TickWindow tickTimes = new TickWindow();

    /** The last tick run, published by the worker after each pass (the main thread sees how far behind it is). */
    volatile long ranTo;

    volatile boolean stopped;
    /** Published by the worker after each tick pass; read by anyone (immutable). */
    volatile TickStats stats = TickStats.NONE;

    NetworkHost(long id, Worker worker, S state, long startTick) {
        this.id = id;
        this.worker = worker;
        this.state = state;
        this.lastTick = startTick;
        this.ranTo = startTick;
        this.targetTick = new AtomicLong(startTick);
    }

    public long id() {
        return id;
    }

    public boolean isStopped() {
        return stopped;
    }

    /** True when called on this network's worker thread. */
    public boolean isOwnerThread() {
        return worker.isCurrent();
    }

    /** Name of the pinned worker thread (diagnostics). */
    public String threadName() {
        return worker.thread().getName();
    }

    void recordTick(long nanos) {
        tickTimes.record(nanos);
    }

    void publishStats() {
        stats = new TickStats(ticksRun, ticksDropped, lastTick, tickTimes.mean(), tickTimes.peak());
    }

    S requireOwned() {
        if (!worker.isCurrent()) {
            throw new IllegalStateException("network " + id + " state touched off its thread ("
                    + Thread.currentThread().getName() + ")");
        }
        return state;
    }

    @Override
    public String toString() {
        return "NetworkHost[" + id + " on " + worker.thread().getName() + (stopped ? ", stopped" : "") + "]";
    }
}
