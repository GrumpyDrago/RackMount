package dev.rackmount.core.runtime;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;

/**
 * The network threads (DESIGN.md §14.2). A fixed pool of workers; each network is pinned to one
 * worker for its whole life, and that worker is the only one that touches its state.
 *
 * <p>Every method here is safe to call from any thread and never blocks, except
 * {@link #shutdown(long)}. Waiting for a {@link #query} result is the caller's choice (the main
 * thread does it only while saving).
 *
 * @param <S> network state type
 */
public final class NetworkRuntime<S> {

    /** Called on the worker for each network tick. */
    @FunctionalInterface
    public interface TickHandler<S> {
        void tick(S state, long tick);
    }

    /** Thrown into query futures of a stopped network. */
    public static final class StoppedException extends RuntimeException {
        public StoppedException(long id) {
            super("network " + id + " is stopped");
        }
    }

    private final List<Worker> workers = new ArrayList<>();
    private final TickHandler<S> tickHandler;
    private final int maxCatchUpTicks;
    private final LongSupplier clock;
    private volatile boolean shutDown;

    /**
     * @param threads         number of network threads (config {@code networkThreads})
     * @param maxCatchUpTicks most missed ticks run in one go; the rest are dropped (DESIGN.md §7.4)
     * @param errorHandler    receives exceptions thrown by tasks; the worker keeps running
     */
    public NetworkRuntime(int threads, int maxCatchUpTicks, String threadName, TickHandler<S> tickHandler,
                          Consumer<Throwable> errorHandler) {
        this(threads, maxCatchUpTicks, threadName, tickHandler, errorHandler, System::nanoTime);
    }

    /** As above, timing ticks with {@code clock} (nanoseconds; tests). */
    public NetworkRuntime(int threads, int maxCatchUpTicks, String threadName, TickHandler<S> tickHandler,
                          Consumer<Throwable> errorHandler, LongSupplier clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
        if (threads < 1) {
            throw new IllegalArgumentException("threads must be >= 1: " + threads);
        }
        if (maxCatchUpTicks < 1) {
            throw new IllegalArgumentException("maxCatchUpTicks must be >= 1: " + maxCatchUpTicks);
        }
        this.tickHandler = Objects.requireNonNull(tickHandler, "tickHandler");
        this.maxCatchUpTicks = maxCatchUpTicks;
        for (int i = 0; i < threads; i++) {
            Worker w = new Worker(threadName + "-" + i, errorHandler);
            workers.add(w);
            w.start();
        }
    }

    public int threadCount() {
        return workers.size();
    }

    // ---- lifecycle of one network --------------------------------------------------------------

    /**
     * Starts a network on the least loaded worker. Lock-free; meant to be called from one thread
     * (the main thread), which keeps the choice of worker deterministic.
     *
     * @param startTick the current game tick; the network will not "catch up" on ticks before it
     */
    public NetworkHost<S> start(long id, S state, long startTick) {
        requireRunning();
        Worker best = workers.get(0);
        for (Worker w : workers) {
            if (w.hostCount.get() < best.hostCount.get()) {
                best = w;
            }
        }
        best.hostCount.incrementAndGet();
        return new NetworkHost<>(id, best, state, startTick);
    }

    /**
     * Runs {@code onStop} on the network's thread after everything already queued for it, then marks
     * it stopped; later commands are ignored and later queries fail with {@link StoppedException}.
     */
    public CompletableFuture<Void> stop(NetworkHost<S> host, Consumer<S> onStop) {
        CompletableFuture<Void> done = new CompletableFuture<>();
        host.worker.submit(() -> {
            if (host.stopped) {
                done.complete(null);
                return;
            }
            try {
                onStop.accept(host.state);
            } finally {
                host.stopped = true;
                host.worker.hostCount.decrementAndGet();
                done.complete(null);
            }
        });
        return done;
    }

    // ---- main → network --------------------------------------------------------------------------

    /** Queues a command for the network's thread. Ignored if the network has stopped. */
    public void post(NetworkHost<S> host, Consumer<S> command) {
        host.worker.submit(() -> {
            if (!host.stopped) {
                command.accept(host.state);
            }
        });
    }

    /**
     * Tells the network the game reached {@code tick}. Coalesced: however many calls arrive while the
     * network is busy, it runs one tick task that catches up at most {@code maxCatchUpTicks}.
     */
    public void tick(NetworkHost<S> host, long tick) {
        host.targetTick.accumulateAndGet(tick, Math::max);
        if (host.tickQueued.compareAndSet(false, true)) {
            host.worker.submit(() -> runTicks(host));
        }
    }

    /** Runs {@code query} on the network's thread; the future completes there. */
    public <T> CompletableFuture<T> query(NetworkHost<S> host, Function<S, T> query) {
        CompletableFuture<T> result = new CompletableFuture<>();
        host.worker.submit(() -> {
            if (host.stopped) {
                result.completeExceptionally(new StoppedException(host.id()));
                return;
            }
            try {
                result.complete(query.apply(host.state));
            } catch (Throwable t) {
                result.completeExceptionally(t);
            }
        });
        return result;
    }

    private void runTicks(NetworkHost<S> host) {
        host.tickQueued.set(false); // ticks raised from now on schedule a new task
        if (host.stopped) {
            return;
        }
        long target = host.targetTick.get();
        long missed = target - host.lastTick;
        if (missed <= 0) {
            return;
        }
        long run = Math.min(missed, maxCatchUpTicks);
        host.ticksDropped += missed - run;
        try {
            for (long t = target - run + 1; t <= target; t++) {
                long start = clock.getAsLong();
                tickHandler.tick(host.state, t);
                host.recordTick(clock.getAsLong() - start);
                host.ticksRun++;
            }
            host.lastTick = target;
        } finally {
            host.publishStats();
        }
    }

    /** Ticks run and dropped so far. Read on the network's thread for an exact value. */
    public CompletableFuture<long[]> tickStats(NetworkHost<S> host) {
        CompletableFuture<long[]> result = new CompletableFuture<>();
        host.worker.submit(() -> result.complete(new long[] {host.ticksRun, host.ticksDropped, host.lastTick}));
        return result;
    }

    /**
     * The network's latest published tick statistics (any thread, never blocks): what its thread
     * had after its last tick pass.
     */
    public TickStats stats(NetworkHost<S> host) {
        return host.stats;
    }

    /** Asserts that the caller is this network's thread and returns its state (for helpers). */
    public S stateOnOwnerThread(NetworkHost<S> host) {
        return host.requireOwned();
    }

    /** Total tasks waiting across all workers (diagnostics). */
    public int queuedTasks() {
        int sum = 0;
        for (Worker w : workers) {
            sum += w.queued();
        }
        return sum;
    }

    // ---- shutdown ------------------------------------------------------------------------------

    /**
     * Lets every worker finish what is already queued (callers queue final snapshots and stops
     * first), then ends the threads. Blocks up to {@code timeoutMillis}; returns false if a worker
     * did not finish in time.
     */
    public boolean shutdown(long timeoutMillis) {
        shutDown = true;
        for (Worker w : workers) {
            w.stopAfterQueued();
        }
        long deadline = System.currentTimeMillis() + timeoutMillis;
        boolean all = true;
        for (Worker w : workers) {
            try {
                long left = Math.max(1, deadline - System.currentTimeMillis());
                all &= w.join(left);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return all;
    }

    public boolean isShutDown() {
        return shutDown;
    }

    private void requireRunning() {
        if (shutDown) {
            throw new IllegalStateException("network runtime is shut down");
        }
    }
}
