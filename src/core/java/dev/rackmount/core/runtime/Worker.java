package dev.rackmount.core.runtime;

import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;

/**
 * One network thread: runs tasks from a lock-free multi-producer queue, one at a time, in order.
 * Producers never block (offer + unpark).
 */
final class Worker implements Runnable {

    private final Queue<Runnable> tasks = new ConcurrentLinkedQueue<>();
    private final AtomicBoolean running = new AtomicBoolean(true);
    private final Consumer<Throwable> errorHandler;
    private final Thread thread;
    final AtomicInteger hostCount = new AtomicInteger();

    Worker(String name, Consumer<Throwable> errorHandler) {
        this.errorHandler = errorHandler;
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

    /** Any thread. Never blocks. */
    void submit(Runnable task) {
        tasks.add(task);
        LockSupport.unpark(thread);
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
        while (true) {
            Runnable task = tasks.poll();
            if (task != null) {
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
            LockSupport.park(this);
        }
    }
}
