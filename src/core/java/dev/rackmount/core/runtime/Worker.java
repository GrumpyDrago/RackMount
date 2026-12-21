package dev.rackmount.core.runtime;

import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;

/**
 * One network thread: runs tasks from a lock-free multi-producer queue, one at a time, in order.
 * Producers never block. Waking a thread is a system call that can also take the producer's core,
 * so the main thread avoids it (DESIGN.md §14.2, §16.6):
 * <ul>
 *   <li>{@link #submit} (queries, stops) wakes a parked worker at once;</li>
 *   <li>{@link #submitQuietly} (ticks, commands) does not: a worker that ran something recently
 *       parks for at most {@code pollNanos} and then looks at its queue on its own. Only a worker
 *       idle for {@code sleepAfterNanos} parks without a timeout ("asleep"), and only then does a
 *       quiet task wake it.</li>
 * </ul>
 *
 * <p>No lost wake-up: the worker sets {@code asleep} and {@code parked} before it looks at the queue
 * a last time, and a producer adds to the queue before it reads them. All are volatile (sequentially
 * consistent), so either the worker sees the task, or the producer sees the flag and unparks it (a
 * permit given before {@code park} makes it return at once). A timed park needs no wake-up: it ends
 * by itself.
 */
final class Worker implements Runnable {

    private final Queue<Runnable> tasks = new ConcurrentLinkedQueue<>();
    private final AtomicBoolean running = new AtomicBoolean(true);
    /** Parked or about to park (timed or not). */
    private volatile boolean parked;
    /** Parked or about to park without a timeout: quiet tasks must wake it. */
    private volatile boolean asleep;
    private final long pollNanos;
    private final long sleepAfterNanos;
    private final Consumer<Throwable> errorHandler;
    private final Thread thread;
    final AtomicInteger hostCount = new AtomicInteger();

    /**
     * @param pollNanos       longest timed park while recently busy; 0 = never poll (every quiet
     *                        task wakes the worker)
     * @param sleepAfterNanos idle this long, the worker parks until woken
     */
    Worker(String name, Consumer<Throwable> errorHandler, long pollNanos, long sleepAfterNanos) {
        if (pollNanos < 0 || sleepAfterNanos < 0) {
            throw new IllegalArgumentException("negative poll or sleep time");
        }
        this.errorHandler = errorHandler;
        this.pollNanos = pollNanos;
        this.sleepAfterNanos = sleepAfterNanos;
        this.thread = new Thread(this, name);
        this.thread.setDaemon(true);
    }

    void start() {
        thread.start();
    }

    Thread thread() {
        return thread;
    }

    boolean isCurrent() {
        return Thread.currentThread() == thread;
    }

    /** Any thread. Never blocks. Wakes the worker. */
    void submit(Runnable task) {
        tasks.add(task);
        if (parked) {
            parked = false; // later producers need not wake it again; the worker sets it anew
            LockSupport.unpark(thread);
        }
    }

    /**
     * Any thread. Never blocks. Wakes the worker only if it is asleep (idle for a long time);
     * otherwise the task runs, in order, when the worker next looks at its queue (within
     * {@code pollNanos}).
     */
    void submitQuietly(Runnable task) {
        tasks.add(task);
        if (asleep) {
            asleep = false;
            parked = false;
            LockSupport.unpark(thread);
        }
    }

    /** Any thread. Wakes the worker now if it has tasks and is parked (tests, pacing). */
    void wake() {
        if (parked && !tasks.isEmpty()) {
            parked = false;
            LockSupport.unpark(thread);
        }
    }

    /** Parked (or about to park) without a timeout (tests). */
    boolean isAsleep() {
        return asleep;
    }

    /** Parked with nothing queued. A worker that is not idle runs its tasks now or within {@code pollNanos}. */
    boolean idle() {
        return parked && tasks.isEmpty();
    }

    int queued() {
        return tasks.size();
    }

    /** Runs everything already queued, then stops. */
    void stopAfterQueued() {
        running.set(false);
        LockSupport.unpark(thread);
    }

    boolean join(long millis) throws InterruptedException {
        thread.join(millis);
        return !thread.isAlive();
    }

    @Override
    public void run() {
        long idleSince = System.nanoTime();
        boolean ranSomething = true;
        while (true) {
            Runnable task = tasks.poll();
            if (task != null) {
                ranSomething = true;
                try {
                    task.run();
                } catch (Throwable t) {
                    errorHandler.accept(t);
                }
                continue;
            }
            if (!running.get()) {
                // Re-check after seeing the stop flag, so a task submitted just before stop still runs.
                if (tasks.isEmpty()) {
                    return;
                }
                continue;
            }
            long now = System.nanoTime();
            if (ranSomething) {
                ranSomething = false;
                idleSince = now;
            }
            long untilSleep = sleepAfterNanos - (now - idleSince);
            boolean sleep = pollNanos == 0 || untilSleep <= 0;
            asleep = sleep;
            parked = true;
            if (tasks.isEmpty() && running.get()) {
                if (sleep) {
                    LockSupport.park(this);
                } else {
                    // Never past the moment it falls asleep: then quiet tasks wake it again.
                    LockSupport.parkNanos(this, Math.min(pollNanos, untilSleep));
                }
            }
            parked = false;
            asleep = false;
        }
    }
}
