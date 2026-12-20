package dev.rackmount.core.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class EffectQueueTest {

    @Test
    void drainStopsAtTheBudgetAndLeftoversCarryOver() {
        EffectQueue<Integer> q = new EffectQueue<>();
        for (int i = 0; i < 10; i++) {
            q.add(i);
        }
        AtomicLong clock = new AtomicLong();
        List<Integer> applied = new ArrayList<>();
        // Each effect "takes" 1 ms on the fake clock; budget is 3 ms.
        int n = q.drain(3_000_000, e -> {
            applied.add(e);
            clock.addAndGet(1_000_000);
        }, clock::get);
        assertEquals(3, n);
        assertEquals(List.of(0, 1, 2), applied);
        assertEquals(7, q.size());
        q.drainAll(applied::add);
        assertEquals(10, applied.size());
        assertEquals(0, q.size());
    }

    @Test
    void atLeastOneEffectRunsEvenWithNoBudget() {
        EffectQueue<Integer> q = new EffectQueue<>();
        q.add(1);
        q.add(2);
        List<Integer> applied = new ArrayList<>();
        assertEquals(1, q.drain(0, applied::add, () -> 0L));
        assertEquals(List.of(1), applied);
    }

    @Test
    void emptyQueueDrainsNothing() {
        assertEquals(0, new EffectQueue<Integer>().drain(1_000, e -> { }, System::nanoTime));
    }
}
