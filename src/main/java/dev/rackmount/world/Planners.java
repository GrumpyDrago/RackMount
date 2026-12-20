package dev.rackmount.world;

import dev.rackmount.config.RackmountConfig;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * The planner threads (DESIGN.md §9.3 step 2, §14.2). Plans are pure functions of immutable
 * snapshots: these threads never touch the world or a network's state (CLAUDE.md rules 1, 2).
 * Daemon threads, created on first use.
 */
final class Planners {

    private static ExecutorService pool;

    private Planners() {
    }

    static synchronized <T> CompletableFuture<T> submit(Supplier<T> plan) {
        if (pool == null) {
            AtomicInteger n = new AtomicInteger();
            pool = Executors.newFixedThreadPool(RackmountConfig.PLANNER_THREADS.get(), r -> {
                Thread t = new Thread(r, "Rackmount Planner " + n.incrementAndGet());
                t.setDaemon(true);
                return t;
            });
        }
        return CompletableFuture.supplyAsync(plan, pool);
    }
}
