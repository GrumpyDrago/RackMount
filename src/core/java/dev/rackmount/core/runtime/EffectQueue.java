package dev.rackmount.core.runtime;

import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * Network → main thread (DESIGN.md §14.2). Network threads add effects without blocking; the main
 * thread drains them each tick within a time budget, and whatever is left carries over.
 *
 * @param <E> effect type
 */
public final class EffectQueue<E> {

    private final Queue<E> queue = new ConcurrentLinkedQueue<>();
    private final AtomicInteger size = new AtomicInteger();

    /** Any thread. Never blocks. */
    public void add(E effect) {
        queue.add(effect);
        size.incrementAndGet();
    }

    public int size() {
        return size.get();
    }

    /**
     * Applies effects in order until the queue is empty or {@code budgetNanos} have passed. At least
     * one effect is applied per call when any is waiting, so the queue always makes progress.
     *
     * @return how many were applied
     */
    public int drain(long budgetNanos, Consumer<? super E> apply, LongSupplier nanoClock) {
        long deadline = nanoClock.getAsLong() + budgetNanos;
        int applied = 0;
        E effect;
        while ((effect = queue.poll()) != null) {
            size.decrementAndGet();
            apply.accept(effect);
            applied++;
            if (nanoClock.getAsLong() >= deadline) {
                break;
            }
        }
        return applied;
    }

    /** Applies everything, ignoring the budget (save, shutdown). */
    public int drainAll(Consumer<? super E> apply) {
        int applied = 0;
        E effect;
        while ((effect = queue.poll()) != null) {
            size.decrementAndGet();
            apply.accept(effect);
            applied++;
        }
        return applied;
    }
}
