package dev.rackmount.core.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.Test;

/**
 * The worker is woken only when it must be (DESIGN.md §14.2, §16.6): no task may ever be left waiting
 * longer than the worker's poll time. Every case polls only every 10 s, longer than a producer waits
 * for its task (5 s), so a lost wake-up fails the test.
 */
class WorkerTest {

    private static final long NEVER = TimeUnit.SECONDS.toNanos(10);

    /**
     * Producers submit with pauses of every length around the moment the worker parks; each task
     * must run without any later submission to wake the worker. A producer waits for its own task
     * before submitting the next, so a lost wake-up would hang it (and fail the test by timeout).
     */
    @Test
    void noLostWakeUpsOneProducer() throws Exception {
        run(1, 30_000, false, NEVER); // queries: always woken
    }

    @Test
    void noLostWakeUpsSeveralProducers() throws Exception {
        run(3, 20_000, false, NEVER);
    }

    /** Quiet tasks (ticks, commands) to a worker that is asleep (idle at once) must wake it. */
    @Test
    void quietTasksWakeASleepingWorker() throws Exception {
        run(2, 20_000, true, 0);
    }

    /** The worker falls asleep 20 µs after its last task (its timed park ends then): quiet tasks race with that. */
    @Test
    void quietTasksAroundFallingAsleep() throws Exception {
        run(3, 20_000, true, 20_000);
    }

    /** A worker that is not asleep runs quiet tasks without being woken, within its poll time. */
    @Test
    void quietTasksRunWithinThePollTime() throws Exception {
        Worker worker = new Worker("test-worker", t -> { throw new AssertionError(t); }, TimeUnit.MILLISECONDS.toNanos(5), NEVER);
        worker.start();
        for (int i = 0; i < 50; i++) {
            CountDownLatch done = new CountDownLatch(1);
            worker.submitQuietly(done::countDown);
            assertTrue(done.await(2, TimeUnit.SECONDS), "a quiet task waited for more than its poll time");
            LockSupport.parkNanos(i * 100_000L); // 0..5 ms: lands anywhere in the worker's poll
        }
        worker.stopAfterQueued();
        assertTrue(worker.join(5_000), "worker did not stop");
    }

    private static void run(int producers, int perProducer, boolean quiet, long sleepAfterNanos) throws Exception {
        Worker worker = new Worker("test-worker", t -> { throw new AssertionError(t); }, NEVER, sleepAfterNanos);
        worker.start();
        AtomicLong ran = new AtomicLong();
        List<Thread> threads = new ArrayList<>();
        for (int p = 0; p < producers; p++) {
            int seed = p;
            Thread t = new Thread(() -> {
                for (int i = 0; i < perProducer; i++) {
                    CountDownLatch done = new CountDownLatch(1);
                    Runnable task = () -> {
                        ran.incrementAndGet();
                        done.countDown();
                    };
                    if (quiet) {
                        worker.submitQuietly(task);
                    } else {
                        worker.submit(task);
                    }
                    try {
                        if (!done.await(5, TimeUnit.SECONDS)) {
                            throw new AssertionError("task " + i + " of producer " + seed + " never ran: lost wake-up");
                        }
                    } catch (InterruptedException e) {
                        throw new RuntimeException(e);
                    }
                    int pause = (i * 31 + seed * 7) % 17; // 0..16: none, spins, short parks
                    if (pause > 12) {
                        LockSupport.parkNanos(pause * 1_000L);
                    } else {
                        for (int s = 0; s < pause * 10; s++) {
                            Thread.onSpinWait();
                        }
                    }
                }
            });
            threads.add(t);
            t.start();
        }
        for (Thread t : threads) {
            t.join(TimeUnit.MINUTES.toMillis(2));
            assertTrue(!t.isAlive(), "a producer is stuck");
        }
        assertEquals((long) producers * perProducer, ran.get());
        worker.stopAfterQueued();
        assertTrue(worker.join(5_000), "worker did not stop");
    }
}
