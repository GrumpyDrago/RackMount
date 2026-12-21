package dev.rackmount.core.processing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class MachinesTest {

    private static final String RACK = "rack";

    private static Machines.Work work(long version, long token, int duration, int maxOps) {
        return new Machines.Work(version, token, duration, maxOps, 8, 20);
    }

    /** Runs {@code ticks} powered ticks and returns the ops finished. */
    private static int run(Machines<String> m, int ticks, List<Machines.Completion<String>> out) {
        int ops = 0;
        for (int i = 0; i < ticks; i++) {
            List<Machines.Completion<String>> tick = new ArrayList<>();
            m.advance(r -> true, tick::add);
            for (Machines.Completion<String> c : tick) {
                ops += c.ops();
            }
            out.addAll(tick);
        }
        return ops;
    }

    @Test
    void finishesOneOpPerDuration() {
        Machines<String> m = new Machines<>();
        m.add(RACK, 8, false);
        m.setWork(RACK, work(1, 7, 200, 64));
        List<Machines.Completion<String>> out = new ArrayList<>();
        assertEquals(0, run(m, 199, out));
        assertEquals(1, run(m, 1, out));
        assertEquals(4, run(m, 800, out));
        Machines.Completion<String> c = out.get(0);
        assertEquals(1, c.version());
        assertEquals(7, c.token());
    }

    @Test
    void speedSetsTheRateAndBatchesCompletionsInOneTick() {
        Machines<String> m = new Machines<>();
        m.configure(new Machines.Settings(600, 0.1, 40, 3.0));
        m.add(RACK, 8, false);
        m.setWork(RACK, work(1, 1, 1, 64));
        List<Machines.Completion<String>> out = new ArrayList<>();
        assertEquals(30, run(m, 10, out));
        assertEquals(10, out.size()); // 3 ops each tick, reported as one completion
        assertEquals(3, out.get(0).ops());
    }

    @Test
    void neverReportsMoreThanMaxOpsUntilNewWorkArrives() {
        // A rack that may not start another op does not progress (as a furnace with a full output).
        Machines<String> m = new Machines<>();
        m.add(RACK, 8, false);
        m.setWork(RACK, work(1, 1, 10, 2));
        List<Machines.Completion<String>> out = new ArrayList<>();
        assertEquals(2, run(m, 500, out));
        assertEquals(0.0, m.views().get(RACK).progress(), 1e-9); // waits without starting a third op
        assertEquals(Machines.Status.IDLE, m.views().get(RACK).status());
        m.setWork(RACK, work(2, 1, 10, 5));
        assertEquals(0, run(m, 9, out));
        assertEquals(1, run(m, 1, out));
        assertEquals(2, out.get(out.size() - 1).version());
    }

    @Test
    void progressResetsForAnotherRecipeOrNoWork() {
        Machines<String> m = new Machines<>();
        m.add(RACK, 8, false);
        m.setWork(RACK, work(1, 1, 100, 10));
        run(m, 50, new ArrayList<>());
        assertEquals(0.5, m.views().get(RACK).progress(), 1e-9);
        m.setWork(RACK, work(2, 2, 100, 10));
        assertEquals(0.0, m.views().get(RACK).progress(), 1e-9);
        run(m, 50, new ArrayList<>());
        m.setWork(RACK, null);
        assertEquals(0.0, m.views().get(RACK).progress(), 1e-9);
    }

    @Test
    void unpoweredRacksDoNotMove() {
        Machines<String> m = new Machines<>();
        m.add(RACK, 8, false);
        m.setWork(RACK, work(1, 1, 10, 10));
        List<Machines.Completion<String>> out = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            m.advance(r -> false, out::add);
        }
        assertTrue(out.isEmpty());
        assertEquals(Machines.Status.NO_POWER, m.views().get(RACK).status());
    }

    @Test
    void drawsIdlePlusActiveOnlyWhileItCanRun() {
        Machines<String> m = new Machines<>();
        m.add(RACK, 5, false);
        assertEquals(5L, m.draws().get(RACK)); // no work: the rack's own idle draw
        m.setWork(RACK, work(1, 1, 10, 1));
        assertEquals(28L, m.draws().get(RACK));
        run(m, 10, new ArrayList<>());
        assertEquals(8L, m.draws().get(RACK)); // its one op is waiting to be applied
    }

    @Test
    void autoSleepAfterIdleThenWakesBeforeRunning() {
        Machines<String> m = new Machines<>();
        m.configure(new Machines.Settings(20, 0.25, 5, 1.0));
        m.add(RACK, 8, true);
        List<Machines.Completion<String>> out = new ArrayList<>();
        run(m, 19, out);
        assertEquals(Machines.Status.IDLE, m.views().get(RACK).status());
        run(m, 1, out);
        assertEquals(Machines.Status.SLEEPING, m.views().get(RACK).status());
        assertEquals(2L, m.draws().get(RACK)); // ceil(8 * 0.25)

        m.setWork(RACK, work(1, 1, 1, 100));
        assertEquals(8L, m.draws().get(RACK)); // waking: full idle, no active draw
        assertEquals(0, run(m, 5, out)); // five waking ticks, no progress
        assertEquals(Machines.Status.WAKING, m.views().get(RACK).status());
        assertEquals(28L, m.draws().get(RACK));
        assertEquals(1, run(m, 1, out));
        assertEquals(Machines.Status.RUNNING, m.views().get(RACK).status());
    }

    @Test
    void alwaysReadyNeverSleeps() {
        Machines<String> m = new Machines<>();
        m.configure(new Machines.Settings(10, 0.1, 40, 1.0));
        m.add(RACK, 8, false);
        run(m, 1000, new ArrayList<>());
        assertEquals(Machines.Status.IDLE, m.views().get(RACK).status());
        m.setWork(RACK, work(1, 1, 1, 1));
        assertEquals(1, run(m, 1, new ArrayList<>()));
    }

    @Test
    void switchingToAlwaysReadyWakesAtOnce() {
        Machines<String> m = new Machines<>();
        m.configure(new Machines.Settings(1, 0.1, 40, 1.0));
        m.add(RACK, 8, true);
        run(m, 2, new ArrayList<>());
        assertEquals(Machines.Status.SLEEPING, m.views().get(RACK).status());
        m.add(RACK, 8, false);
        m.setWork(RACK, work(1, 1, 1, 1));
        assertEquals(1, run(m, 1, new ArrayList<>()));
    }

    @Test
    void removedRacksAreForgotten() {
        Machines<String> m = new Machines<>();
        m.add(RACK, 8, false);
        m.remove(RACK);
        m.setWork(RACK, work(1, 1, 1, 1));
        assertEquals(0, m.size());
        assertTrue(m.draws().isEmpty());
    }

    // ---- lanes (factories, DESIGN.md §7.8) ---------------------------------------------------------

    private static Machines.Work lanes(long version, Machines.Lane... lanes) {
        return new Machines.Work(version, List.of(lanes), 8, 20);
    }

    @Test
    void lanesRunSideBySideAndReportEachLane() {
        Machines<String> m = new Machines<>();
        m.add(RACK, 8, false);
        m.setWork(RACK, lanes(1, new Machines.Lane(5, 10, 64), new Machines.Lane(6, 20, 64), new Machines.Lane(0, 1, 0)));
        List<Machines.Completion<String>> out = new ArrayList<>();
        assertEquals(3, run(m, 20, out)); // lane 0 twice, lane 1 once, lane 2 waits
        assertEquals(2, out.stream().filter(c -> c.lane() == 0 && c.token() == 5).mapToInt(Machines.Completion::ops).sum());
        assertEquals(1, out.stream().filter(c -> c.lane() == 1 && c.token() == 6).mapToInt(Machines.Completion::ops).sum());
        assertTrue(out.stream().noneMatch(c -> c.lane() == 2));
    }

    @Test
    void drawCountsRunningLanes() {
        Machines<String> m = new Machines<>();
        m.add(RACK, 8, false);
        m.setWork(RACK, lanes(1, new Machines.Lane(1, 10, 64), new Machines.Lane(2, 10, 64), new Machines.Lane(0, 1, 0)));
        assertEquals(8 + 2 * 20, m.draws().get(RACK));
        m.setWork(RACK, lanes(2, new Machines.Lane(1, 10, 0), new Machines.Lane(2, 10, 0), new Machines.Lane(0, 1, 0)));
        assertEquals(8, m.draws().get(RACK));
    }

    @Test
    void eachLaneKeepsItsProgressWhileItsRecipeStays() {
        Machines<String> m = new Machines<>();
        m.add(RACK, 8, false);
        m.setWork(RACK, lanes(1, new Machines.Lane(1, 10, 64), new Machines.Lane(2, 10, 64)));
        List<Machines.Completion<String>> out = new ArrayList<>();
        run(m, 6, out);
        // Lane 1 changes its recipe: it starts over, lane 0 carries on.
        m.setWork(RACK, lanes(2, new Machines.Lane(1, 10, 64), new Machines.Lane(3, 10, 64)));
        run(m, 4, out);
        assertEquals(1, out.stream().filter(c -> c.lane() == 0).count());
        assertEquals(0, out.stream().filter(c -> c.lane() == 1).count());
        assertEquals(List.of(0.0, 0.4), m.views().get(RACK).lanes());
        run(m, 6, out);
        assertEquals(1, out.stream().filter(c -> c.lane() == 1 && c.token() == 3).count());
    }

    @Test
    void aFullLaneStopsAloneAndTheRackStaysRunning() {
        Machines<String> m = new Machines<>();
        m.add(RACK, 8, false);
        m.setWork(RACK, lanes(1, new Machines.Lane(1, 5, 1), new Machines.Lane(2, 5, 64)));
        List<Machines.Completion<String>> out = new ArrayList<>();
        assertEquals(1 + 4, run(m, 20, out));
        assertEquals(Machines.Status.RUNNING, m.views().get(RACK).status());
        assertEquals(8 + 20, m.draws().get(RACK)); // only lane 1 still draws
    }
}
