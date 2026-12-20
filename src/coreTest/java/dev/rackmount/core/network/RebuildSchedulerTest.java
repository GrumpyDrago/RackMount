package dev.rackmount.core.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import org.junit.jupiter.api.Test;

class RebuildSchedulerTest {

    @Test
    void requestsInOneTickBecomeOneBatchAfterTheDebounce() {
        RebuildScheduler<Integer> s = new RebuildScheduler<>(2, 20);
        for (int i = 0; i < 20; i++) {
            s.request(i, 100);
        }
        assertTrue(s.poll(100).isEmpty());
        assertTrue(s.poll(101).isEmpty());
        Set<Integer> batch = s.poll(102);
        assertEquals(20, batch.size());
        assertFalse(s.hasPending());
        assertTrue(s.poll(103).isEmpty());
    }

    @Test
    void newRequestsPushTheBatchBack() {
        RebuildScheduler<Integer> s = new RebuildScheduler<>(2, 20);
        s.request(1, 100);
        s.request(2, 101);
        assertTrue(s.poll(102).isEmpty());
        assertEquals(Set.of(1, 2), s.poll(103));
    }

    @Test
    void continuousRequestsStillRebuildAtTheMaximumDelay() {
        RebuildScheduler<Integer> s = new RebuildScheduler<>(2, 5);
        for (int tick = 100; tick < 105; tick++) {
            s.request(tick, tick);
            assertTrue(s.poll(tick).isEmpty());
        }
        s.request(105, 105);
        assertEquals(6, s.poll(105).size());
    }

    @Test
    void zeroDebounceIsImmediate() {
        RebuildScheduler<Integer> s = new RebuildScheduler<>(0, 0);
        s.request(1, 7);
        assertEquals(Set.of(1), s.poll(7));
    }

    @Test
    void invalidSettingsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new RebuildScheduler<Integer>(-1, 5));
        assertThrows(IllegalArgumentException.class, () -> new RebuildScheduler<Integer>(5, 2));
    }
}
