package dev.rackmount.core.crafting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;

class CraftJobTest {

    private static final Pattern<String, String> PLANKS =
            new Pattern<>(Map.of("log", 1L), Map.of("planks", 4L), "bench", 0, 0, "planks");
    private static final Pattern<String, String> STICKS =
            new Pattern<>(Map.of("planks", 2L), Map.of("stick", 4L), "bench", 0, 1, "sticks");

    private static CraftJob<String, String> sticksJob() {
        CraftPlan<String, String> plan = Planner.plan("stick", 8, Map.of("log", 5L),
                new PatternBook<>(List.of(PLANKS, STICKS)), Set.of("bench"), Planner.Limits.of(32, 1000));
        assertTrue(plan.startable());
        return CraftJob.start(1, plan);
    }

    /** The main thread skips unchanged jobs (DESIGN.md §16.6): every change must change the version. */
    @Test
    void everyChangeChangesTheVersion() {
        CraftJob<String, String> job = sticksJob();
        java.util.function.LongSupplier v = job::version;
        long before = v.getAsLong();
        assertEquals(0, job.possible(1, Map.of("planks", 2L), 64));
        assertEquals(0, job.claim(1, Map.of("planks", 2L), 1), "nothing to claim");
        assertEquals(before, v.getAsLong(), "queries and failed claims change nothing");
        long c = job.claim(0, Map.of("log", 1L), 1);
        assertTrue(v.getAsLong() != before, "claim");
        before = v.getAsLong();
        job.finish(c, 1, Map.of("planks", 4L));
        assertTrue(v.getAsLong() != before, "finish");
        before = v.getAsLong();
        long c2 = job.claim(1, Map.of("planks", 2L), 1);
        before = v.getAsLong();
        job.release(c2);
        assertTrue(v.getAsLong() != before, "release");
        before = v.getAsLong();
        job.putBack("log", 1);
        assertTrue(v.getAsLong() != before, "putBack");
        before = v.getAsLong();
        job.cancel();
        assertTrue(v.getAsLong() != before, "cancel");
        before = v.getAsLong();
        job.takeBuffer();
        assertTrue(v.getAsLong() != before, "takeBuffer");
    }

    @Test
    void runsToTheEnd() {
        CraftJob<String, String> job = sticksJob();
        assertEquals(Map.of("log", 1L), job.buffer());
        assertEquals(0, job.possible(1, Map.of("planks", 2L), 64), "no planks yet");
        long c = job.claim(0, Map.of("log", 1L), 1);
        assertTrue(c > 0);
        assertEquals(Map.of(), job.buffer());
        assertEquals(Map.of("log", 1L), job.contents(), "held by the batch, still the job's");
        assertEquals(1, job.finish(c, 1, Map.of("planks", 4L)));
        assertEquals(Map.of("planks", 4L), job.buffer());
        long s = job.claim(1, Map.of("planks", 2L), job.possible(1, Map.of("planks", 2L), 64));
        assertEquals(2, job.opsLeft(s));
        job.finish(s, 1, Map.of("stick", 4L));
        assertFalse(job.finished());
        job.finish(s, 5, Map.of("stick", 4L)); // only 1 was left
        assertTrue(job.finished());
        assertEquals(Map.of("stick", 8L), job.buffer());
        assertEquals(job.totalCrafts(), job.doneCrafts());
    }

    @Test
    void claimNeedsEnoughAndChangesNothingOtherwise() {
        CraftJob<String, String> job = sticksJob();
        assertEquals(0, job.claim(0, Map.of("log", 2L), 1));
        assertEquals(0, job.claim(0, Map.of("log", 1L), 2), "only one craft planned");
        assertEquals(Map.of("log", 1L), job.buffer());
    }

    @Test
    void cancelReturnsEverything() {
        CraftJob<String, String> job = sticksJob();
        long c = job.claim(0, Map.of("log", 1L), 1);
        job.cancel();
        assertEquals(0, job.opsLeft(c));
        assertEquals(0, job.finish(c, 1, Map.of("planks", 4L)), "a released batch adds nothing");
        assertEquals(0, job.possible(0, Map.of("log", 1L), 1));
        assertEquals(Map.of("log", 1L), job.takeBuffer());
        assertTrue(job.buffer().isEmpty());
        job.putBack("log", 1);
        assertEquals(Map.of("log", 1L), job.buffer());
    }

    @Test
    void savedStateResumes() {
        CraftJob<String, String> job = sticksJob();
        long c = job.claim(0, Map.of("log", 1L), 1);
        job.finish(c, 1, Map.of("planks", 4L));
        job.claim(1, Map.of("planks", 2L), 1);
        // What a save keeps: contents and remaining crafts; running batches start over.
        List<Long> remaining = job.steps().stream().map(CraftJob.Step::remaining).toList();
        CraftJob<String, String> loaded = new CraftJob<>(job.id(), job.target(), job.amount(),
                job.steps().stream().map(CraftJob.Step::pattern).toList(), remaining, job.contents(),
                job.totalCrafts(), job.cancelled());
        assertEquals(Map.of("planks", 4L), loaded.buffer());
        assertEquals(2, loaded.possible(1, Map.of("planks", 2L), 64));
    }

    /** Random batches, finishes and releases: items are only ever created by finished crafts. */
    @Test
    void conservation() {
        Random random = new Random(7);
        for (int round = 0; round < 200; round++) {
            CraftJob<String, String> job = sticksJob();
            Map<String, Long> made = new HashMap<>();
            Map<String, Long> used = new HashMap<>();
            List<Long> open = new ArrayList<>();
            Map<Long, Integer> claimStep = new HashMap<>();
            for (int i = 0; i < 60; i++) {
                int step = random.nextInt(2);
                Map<String, Long> per = step == 0 ? Map.of("log", 1L) : Map.of("planks", 2L);
                Map<String, Long> out = step == 0 ? Map.of("planks", 4L) : Map.of("stick", 4L);
                switch (random.nextInt(4)) {
                    case 0 -> {
                        long n = job.possible(step, per, 1 + random.nextInt(3));
                        long id = job.claim(step, per, n);
                        if (id > 0) {
                            open.add(id);
                            claimStep.put(id, step);
                        }
                    }
                    case 1, 2 -> {
                        if (!open.isEmpty()) {
                            long id = open.get(random.nextInt(open.size()));
                            long left = job.opsLeft(id);
                            // The claim's step says which inputs it used and which outputs it makes.
                            // Half the time the outputs come with the finish, else they are put back after.
                            boolean logs = claimStep.get(id) == 0;
                            Map<String, Long> o = logs ? Map.of("planks", 4L) : Map.of("stick", 4L);
                            boolean direct = random.nextBoolean();
                            long n = job.finish(id, 1 + random.nextInt(2), direct ? o : Map.of());
                            if (n > 0) {
                                o.forEach((k, v) -> {
                                    if (!direct) {
                                        job.putBack(k, v * n);
                                    }
                                    made.merge(k, v * n, Long::sum);
                                });
                                (logs ? Map.of("log", 1L) : Map.of("planks", 2L))
                                        .forEach((k, v) -> used.merge(k, v * n, Long::sum));
                            }
                            if (left - n <= 0) {
                                open.remove(id);
                            }
                        }
                    }
                    default -> {
                        if (!open.isEmpty()) {
                            job.release(open.remove(random.nextInt(open.size())));
                        }
                    }
                }
                Map<String, Long> expected = new HashMap<>(Map.of("log", 1L));
                made.forEach((k, v) -> expected.merge(k, v, Long::sum));
                used.forEach((k, v) -> expected.merge(k, -v, Long::sum));
                expected.values().removeIf(v -> v == 0);
                assertEquals(expected, job.contents(), "round " + round + " step " + i);
                assertEquals(job.contents().values().stream().mapToLong(Long::longValue).sum(), job.heldCount(),
                        "heldCount is the sum of contents, round " + round + " step " + i);
                for (CraftJob.Step<String, String> st : job.steps()) {
                    assertTrue(st.inFlight() >= 0 && st.remaining() >= st.inFlight());
                }
            }
            long before = job.heldCount();
            job.cancel();
            assertEquals(before, job.heldCount(), "cancelling moves batches to the buffer");
            Map<String, Long> taken = job.takeBuffer();
            assertEquals(before, taken.values().stream().mapToLong(Long::longValue).sum());
            assertEquals(0, job.heldCount(), "nothing held after taking the buffer");
        }
    }
}
