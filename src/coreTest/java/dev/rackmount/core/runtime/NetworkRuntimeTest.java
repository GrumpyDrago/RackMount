package dev.rackmount.core.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class NetworkRuntimeTest {

    /** Test state: records what ran, and on which thread. Touched only by its worker. */
    static final class State {
        final List<Integer> commands = new ArrayList<>();
        final List<Long> ticks = new ArrayList<>();
        final Set<String> threads = new HashSet<>();
    }

    final List<Throwable> errors = new CopyOnWriteArrayList<>();
    NetworkRuntime<State> runtime;

    NetworkRuntime<State> runtime(int threads, int maxCatchUp) {
        runtime = new NetworkRuntime<>(threads, maxCatchUp, "test-net",
                (s, tick) -> {
                    s.ticks.add(tick);
                    s.threads.add(Thread.currentThread().getName());
                },
                errors::add);
        return runtime;
    }

    @AfterEach
    void tearDown() {
        if (runtime != null && !runtime.isShutDown()) {
            assertTrue(runtime.shutdown(5_000), "workers did not stop");
        }
    }

    static <T> T await(CompletableFuture<T> f) throws Exception {
        return f.get(5, TimeUnit.SECONDS);
    }

    /** Blocks the worker of {@code host} until the returned latch is released. */
    CountDownLatch freeze(NetworkHost<State> host) throws InterruptedException {
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch frozen = new CountDownLatch(1);
        runtime.post(host, s -> {
            frozen.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        runtime.wakeAll(); // commands wait for the next wake (a tick or a query): run this one now
        assertTrue(frozen.await(5, TimeUnit.SECONDS));
        return release;
    }

    @Test
    void commandsRunInOrderOnThePinnedThread() throws Exception {
        runtime(2, 20);
        NetworkHost<State> host = runtime.start(1, new State(), 0);
        for (int i = 0; i < 1000; i++) {
            int n = i;
            runtime.post(host, s -> {
                s.commands.add(n);
                s.threads.add(Thread.currentThread().getName());
            });
        }
        State s = await(runtime.query(host, st -> st));
        List<Integer> expected = new ArrayList<>();
        for (int i = 0; i < 1000; i++) {
            expected.add(i);
        }
        assertEquals(expected, s.commands);
        assertEquals(Set.of(host.threadName()), s.threads);
    }

    @Test
    void networksAreSpreadOverWorkersAndStayPinned() throws Exception {
        runtime(2, 20);
        NetworkHost<State> a = runtime.start(1, new State(), 0);
        NetworkHost<State> b = runtime.start(2, new State(), 0);
        assertNotEquals(a.threadName(), b.threadName());
        for (long t = 1; t <= 50; t++) {
            runtime.tick(a, t);
            runtime.tick(b, t);
        }
        assertEquals(Set.of(a.threadName()), await(runtime.query(a, s -> Set.copyOf(s.threads))));
        assertEquals(Set.of(b.threadName()), await(runtime.query(b, s -> Set.copyOf(s.threads))));
    }

    @Test
    void stateCanOnlyBeReachedOnTheOwnerThread() throws Exception {
        runtime(1, 20);
        NetworkHost<State> host = runtime.start(1, new State(), 0);
        assertFalse(host.isOwnerThread());
        assertThrows(IllegalStateException.class, () -> runtime.stateOnOwnerThread(host));
        boolean ownedThere = await(runtime.query(host, s -> host.isOwnerThread() && runtime.stateOnOwnerThread(host) == s));
        assertTrue(ownedThere);
    }

    @Test
    void ticksAreCoalescedAndCatchUpIsCapped() throws Exception {
        runtime(1, 20);
        NetworkHost<State> host = runtime.start(1, new State(), 0);
        CountDownLatch release = freeze(host);
        for (long t = 1; t <= 100; t++) {
            runtime.tick(host, t);
        }
        assertTrue(runtime.queuedTasks() <= 2, "ticks were not coalesced: " + runtime.queuedTasks() + " tasks");
        release.countDown();
        List<Long> ticks = await(runtime.query(host, s -> List.copyOf(s.ticks)));
        assertEquals(20, ticks.size());
        assertEquals(81L, ticks.get(0));
        assertEquals(100L, ticks.get(19));
        long[] stats = await(runtime.tickStats(host));
        assertEquals(20, stats[0]);
        assertEquals(80, stats[1]);
        assertEquals(100, stats[2]);
    }

    @Test
    void aNetworkStartedLateDoesNotReplayOlderTicks() throws Exception {
        runtime(1, 20);
        NetworkHost<State> host = runtime.start(1, new State(), 5_000);
        runtime.tick(host, 5_001);
        runtime.tick(host, 4_000); // stale: ignored
        assertEquals(List.of(5_001L), await(runtime.query(host, s -> List.copyOf(s.ticks))));
    }

    @Test
    void stopRunsAfterQueuedCommandsAndLaterWorkIsIgnored() throws Exception {
        runtime(1, 20);
        NetworkHost<State> host = runtime.start(1, new State(), 0);
        List<Integer> seenAtStop = new CopyOnWriteArrayList<>();
        runtime.post(host, s -> s.commands.add(1));
        runtime.post(host, s -> s.commands.add(2));
        await(runtime.stop(host, s -> seenAtStop.addAll(s.commands)));
        assertEquals(List.of(1, 2), seenAtStop);
        assertTrue(host.isStopped());

        AtomicLong ran = new AtomicLong();
        runtime.post(host, s -> ran.incrementAndGet());
        runtime.tick(host, 10);
        ExecutionException e = assertThrows(ExecutionException.class, () -> await(runtime.query(host, s -> 1)));
        assertInstanceOf(NetworkRuntime.StoppedException.class, e.getCause());
        assertEquals(0, ran.get());
        await(runtime.stop(host, s -> seenAtStop.add(99))); // stopping twice is harmless
        assertEquals(List.of(1, 2), seenAtStop);
    }

    @Test
    void aFailingCommandDoesNotKillTheThread() throws Exception {
        runtime(1, 20);
        NetworkHost<State> host = runtime.start(1, new State(), 0);
        runtime.post(host, s -> {
            throw new IllegalStateException("boom");
        });
        runtime.post(host, s -> s.commands.add(7));
        assertEquals(List.of(7), await(runtime.query(host, s -> List.copyOf(s.commands))));
        assertEquals(1, errors.size());
    }

    @Test
    void failingQueryCompletesExceptionally() {
        runtime(1, 20);
        NetworkHost<State> host = runtime.start(1, new State(), 0);
        ExecutionException e = assertThrows(ExecutionException.class,
                () -> await(runtime.query(host, s -> { throw new IllegalArgumentException("bad"); })));
        assertInstanceOf(IllegalArgumentException.class, e.getCause());
    }

    @Test
    void shutdownFinishesQueuedWorkFirst() throws Exception {
        runtime(2, 20);
        List<Integer> done = new CopyOnWriteArrayList<>();
        for (int n = 0; n < 10; n++) {
            NetworkHost<State> host = runtime.start(n, new State(), 0);
            int id = n;
            runtime.stop(host, s -> done.add(id));
        }
        assertTrue(runtime.shutdown(5_000));
        assertEquals(10, done.size());
        assertThrows(IllegalStateException.class, () -> runtime.start(99, new State(), 0));
    }

    @Test
    void invalidSettingsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new NetworkRuntime<State>(0, 20, "x", (s, t) -> { }, e -> { }));
        assertThrows(IllegalArgumentException.class, () -> new NetworkRuntime<State>(1, 0, "x", (s, t) -> { }, e -> { }));
    }

    // ---- Phase 3 acceptance: 100 networks, the main thread never waits -------------------------------

    /**
     * Every worker is frozen while the "main thread" runs 1,000 server ticks against 100 networks.
     * If any main-thread call waited on a network thread this would deadlock and time out.
     */
    @Test
    void mainThreadNeverWaitsEvenWhenEveryNetworkThreadIsStuck() throws Exception {
        runtime(2, 20);
        List<NetworkHost<State>> hosts = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            hosts.add(runtime.start(i, new State(), 0));
        }
        // Freeze both workers (hosts 0 and 1 sit on different workers).
        CountDownLatch release0 = freeze(hosts.get(0));
        CountDownLatch release1 = freeze(hosts.get(1));

        EffectQueue<Runnable> effects = new EffectQueue<>();
        long[] tickNanos = new long[1000];
        org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            for (int tick = 1; tick <= 1000; tick++) {
                long start = System.nanoTime();
                for (NetworkHost<State> h : hosts) {
                    runtime.tick(h, tick);
                    int n = tick;
                    runtime.post(h, s -> s.commands.add(n));
                }
                effects.drain(TimeUnit.MILLISECONDS.toNanos(2), Runnable::run, System::nanoTime);
                tickNanos[tick - 1] = System.nanoTime() - start;
            }
        });
        release0.countDown();
        release1.countDown();

        // Every command arrived exactly once and in order; ticks were capped.
        for (NetworkHost<State> h : hosts) {
            List<Integer> cmds = await(runtime.query(h, s -> List.copyOf(s.commands)));
            assertEquals(1000, cmds.size());
            for (int i = 0; i < 1000; i++) {
                assertEquals(i + 1, cmds.get(i));
            }
            long[] stats = await(runtime.tickStats(h));
            assertEquals(1000, stats[2], "network did not reach the last tick");
        }
        long[] sorted = tickNanos.clone();
        java.util.Arrays.sort(sorted);
        long median = sorted[sorted.length / 2];
        // Posting to 100 networks is queue work only; a median far below a 50 ms server tick.
        assertTrue(median < TimeUnit.MILLISECONDS.toNanos(5), "median main tick " + median / 1000 + " µs");
    }

    /** Networks doing slow work do not slow the main thread down. */
    @Test
    void slowNetworksDoNotSlowTheMainThread() throws Exception {
        runtime = new NetworkRuntime<>(2, 20, "slow-net", (s, tick) -> {
            long until = System.nanoTime() + TimeUnit.MICROSECONDS.toNanos(500);
            while (System.nanoTime() < until) {
                Thread.onSpinWait(); // 0.5 ms of busy work per network tick
            }
        }, errors::add);
        List<NetworkHost<State>> hosts = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            hosts.add(runtime.start(i, new State(), 0));
        }
        List<Long> mainNanos = new ArrayList<>();
        for (int tick = 1; tick <= 200; tick++) {
            long start = System.nanoTime();
            for (NetworkHost<State> h : hosts) {
                runtime.tick(h, tick);
            }
            mainNanos.add(System.nanoTime() - start);
        }
        Collections.sort(mainNanos);
        long p95 = mainNanos.get(189);
        assertTrue(p95 < TimeUnit.MILLISECONDS.toNanos(5), "p95 main tick " + p95 / 1000 + " µs");
        assertTrue(errors.isEmpty());
    }

    /**
     * The profiler's numbers: every tick is timed with the runtime's clock; the mean and the peak
     * are over the last {@value TickStats#WINDOW} ticks; dropped ticks are counted; anyone can read
     * the published stats without asking the network thread.
     */
    /**
     * networkPollMillis (DESIGN.md §14.2): ticks and commands never wake a network thread that is
     * polling; a query does, and runs after them. A thread that was idle long enough sleeps, and then
     * the next tick wakes it.
     */
    @Test
    void ticksAndCommandsDoNotWakeAPollingThread() throws Exception {
        long never = TimeUnit.SECONDS.toNanos(30);
        runtime = new NetworkRuntime<>(1, 20, never, never, "test-net", (st, tick) -> st.ticks.add(tick), errors::add,
                System::nanoTime);
        NetworkHost<State> host = runtime.start(1, new State(), 0);
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (runtime.busyWorkers() > 0 && System.nanoTime() < until) {
            Thread.sleep(1); // the thread starts and parks (polling: its first park is timed)
        }
        assertEquals(0, runtime.busyWorkers(), "thread did not park");
        runtime.tick(host, 1);
        runtime.post(host, s -> s.commands.add(1));
        Thread.sleep(100);
        assertEquals(0, runtime.stats(host).ticksRun(), "a tick woke the thread");
        assertEquals(2, runtime.queuedTasks(), "the tick task and the command wait");
        // A query wakes it at once and runs after what was queued before it.
        assertEquals(List.of(1), await(runtime.query(host, s -> List.copyOf(s.commands))));
        assertEquals(List.of(1L), await(runtime.query(host, s -> List.copyOf(s.ticks))));
        assertTrue(errors.isEmpty(), errors.toString());
    }

    @Test
    void aPollingThreadRunsTicksOnItsOwn() throws Exception {
        runtime = new NetworkRuntime<>(1, 20, TimeUnit.MILLISECONDS.toNanos(5), TimeUnit.SECONDS.toNanos(30), "test-net",
                (st, tick) -> st.ticks.add(tick), errors::add, System::nanoTime);
        NetworkHost<State> host = runtime.start(1, new State(), 0);
        for (long t = 1; t <= 20; t++) {
            runtime.tick(host, t);
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (runtime.stats(host).ticksRun() < t && System.nanoTime() < until) {
                Thread.sleep(1);
            }
            assertEquals(t, runtime.stats(host).ticksRun(), "tick " + t + " not run within the poll time");
        }
        assertTrue(errors.isEmpty(), errors.toString());
    }

    /**
     * The game ticking much faster than the thread polls ({@code /tick sprint}): a network half of
     * maxCatchUpTicks behind is woken by the tick, so it drops nothing.
     */
    @Test
    void aFastGameWakesAThreadThatFallsBehind() throws Exception {
        long never = TimeUnit.SECONDS.toNanos(30);
        runtime = new NetworkRuntime<>(1, 20, never, never, "test-net", (st, tick) -> st.ticks.add(tick), errors::add,
                System::nanoTime);
        NetworkHost<State> host = runtime.start(1, new State(), 0);
        for (long t = 1; t <= 500; t++) {
            runtime.tick(host, t);
            java.util.concurrent.locks.LockSupport.parkNanos(1_000_000); // 1,000 ticks a second
        }
        long[] stats = await(runtime.tickStats(host));
        assertEquals(500, stats[0] + stats[1], "every tick run or dropped");
        assertEquals(0, stats[1], "ticks dropped while the game sprinted");
        assertTrue(errors.isEmpty(), errors.toString());
    }

    /** Asleep, the thread polls no more (parked until woken): only the tick itself can wake it. */
    @Test
    void aTickWakesASleepingThread() throws Exception {
        runtime = new NetworkRuntime<>(1, 20, TimeUnit.MILLISECONDS.toNanos(5), TimeUnit.MILLISECONDS.toNanos(20), "test-net",
                (st, tick) -> st.ticks.add(tick), errors::add, System::nanoTime);
        NetworkHost<State> host = runtime.start(1, new State(), 0);
        for (long t = 1; t <= 5; t++) {
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!runtime.allAsleep() && System.nanoTime() < until) {
                Thread.sleep(1);
            }
            assertTrue(runtime.allAsleep(), "thread never fell asleep");
            runtime.tick(host, t);
            until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (runtime.stats(host).ticksRun() < t && System.nanoTime() < until) {
                Thread.sleep(1);
            }
            assertEquals(t, runtime.stats(host).ticksRun(), "the tick did not wake the sleeping thread");
        }
        assertTrue(errors.isEmpty(), errors.toString());
    }

    @Test
    void tickStatsArePublished() throws Exception {
        java.util.concurrent.atomic.AtomicLong now = new java.util.concurrent.atomic.AtomicLong();
        java.util.concurrent.atomic.AtomicLong cost = new java.util.concurrent.atomic.AtomicLong(1_000);
        runtime = new NetworkRuntime<>(1, 5, "test-net", (st, tick) -> now.addAndGet(cost.get()), errors::add, now::get);
        NetworkHost<State> host = runtime.start(1, new State(), 0);
        assertEquals(TickStats.NONE, runtime.stats(host));

        runtime.tick(host, 1);
        await(runtime.query(host, st -> 0));
        TickStats one = runtime.stats(host);
        assertEquals(1, one.ticksRun());
        assertEquals(1, one.lastTick());
        assertEquals(1_000, one.meanNanos());
        assertEquals(1_000, one.peakNanos());

        CountDownLatch release = freeze(host);
        runtime.tick(host, 13); // 12 missed, at most 5 run
        release.countDown();
        await(runtime.query(host, st -> 0));
        TickStats late = runtime.stats(host);
        assertEquals(6, late.ticksRun());
        assertEquals(7, late.ticksDropped());
        assertEquals(13, late.lastTick());

        cost.set(9_000);
        runtime.tick(host, 14); // one slow tick
        await(runtime.query(host, st -> 0));
        TickStats slow = runtime.stats(host);
        assertEquals(9_000, slow.peakNanos());
        assertEquals((6 * 1_000 + 9_000) / 7, slow.meanNanos());

        cost.set(2_000);
        for (long t = 15; t < 15 + TickStats.WINDOW; t++) {
            runtime.tick(host, t);
            await(runtime.query(host, st -> 0));
        }
        TickStats later = runtime.stats(host);
        assertEquals(2_000, later.peakNanos(), "the slow tick left the window");
        assertEquals(2_000, later.meanNanos());
        assertTrue(errors.isEmpty(), errors.toString());
    }
}
