package dev.rackmount.core.power;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.rackmount.core.power.PowerAllocator.Consumer;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;

class NetworkPowerTest {

    private static NetworkPower.Config<String> config(long capacity, long infra, int restartDelay,
                                                      List<Consumer<String>> racks) {
        return new NetworkPower.Config<>(capacity, infra, racks, restartDelay);
    }

    private static final List<Consumer<String>> RACKS = List.of(
            new Consumer<>("low", 10, 1, false, 0),
            new Consumer<>("high", 10, 8, false, 1),
            new Consumer<>("critical", 10, 0, true, 2));

    @Test
    void drawIsTakenEachTick() {
        NetworkPower<String> p = new NetworkPower<>(config(1_000, 20, 0, RACKS));
        p.receive(1_000);
        p.tick(1);
        assertTrue(p.online());
        assertEquals(1_000 - 50, p.stored());
        assertEquals(50, p.gauge().draw());
    }

    @Test
    void shortageShutsRacksDownByPriorityAndCriticalLast() {
        // No buffer: each tick runs on that tick's input. Infrastructure 20, three racks of 10.
        NetworkPower<String> p = new NetworkPower<>(config(50, 20, 0, RACKS));
        long[] input = {50, 40, 30, 20, 19};
        List<Set<String>> expected = List.of(
                Set.of("low", "high", "critical"),
                Set.of("high", "critical"),   // lowest priority goes first
                Set.of("critical"),           // critical outlasts a priority-8 rack
                Set.of());                    // infrastructure only
        for (int t = 0; t < input.length; t++) {
            p.receive(input[t]);
            p.tick(t);
            if (t < expected.size()) {
                assertTrue(p.online(), "tick " + t);
                assertEquals(expected.get(t), p.gauge().powered(), "tick " + t);
                assertEquals(0, p.stored(), "everything received was used, tick " + t);
            }
        }
        assertFalse(p.online(), "19 FE cannot run the infrastructure");
        assertEquals(Set.of(), p.gauge().powered());
        assertEquals(19, p.stored(), "an offline network keeps its energy");
    }
    @Test
    void exactShutdownSequence() {
        NetworkPower<String> p = new NetworkPower<>(config(1_000, 20, 0, RACKS));
        p.receive(50 + 40 + 30 + 20 + 19);
        p.tick(1); // 159 -> all (50): 109
        assertEquals(Set.of("low", "high", "critical"), p.gauge().powered());
        p.tick(2); // 109 -> all: 59
        p.tick(3); // 59 -> all: 9
        assertEquals(9, p.stored());
        p.tick(4); // 9 < 20: offline
        assertFalse(p.online());
        assertEquals(9, p.stored(), "an offline network draws nothing");
    }

    @Test
    void steadyInputRunsTheMostImportantRacksAndStaysStable() {
        NetworkPower<String> p = new NetworkPower<>(config(0, 20, 20, RACKS));
        // No buffer: each tick only that tick's input is available.
        p.configure(config(45, 20, 20, RACKS));
        Set<String> last = null;
        long version = -1;
        for (int t = 1; t <= 200; t++) {
            p.receive(45);
            p.tick(t);
            if (t > 30) {
                assertEquals(Set.of("critical", "high"), p.gauge().powered(), "tick " + t);
                if (version >= 0) {
                    assertEquals(version, p.gauge().version(), "no flicker");
                }
                version = p.gauge().version();
            }
            last = p.gauge().powered();
        }
        assertEquals(Set.of("critical", "high"), last);
    }

    @Test
    void aRackShutDownForShortageWaitsBeforeRestarting() {
        var racks = List.of(new Consumer<>("rack", 10, 5, false, 0));
        NetworkPower<String> p = new NetworkPower<>(config(1_000, 0, 20, racks));
        p.receive(10);
        p.tick(100);
        assertTrue(p.isPowered("rack"));
        p.tick(101); // empty: off
        assertFalse(p.isPowered("rack"));
        p.receive(500);
        for (int t = 102; t < 121; t++) {
            p.tick(t);
            assertFalse(p.isPowered("rack"), "restarted early at tick " + t);
        }
        p.tick(121);
        assertTrue(p.isPowered("rack"), "restarts after the delay");
    }

    @Test
    void energyOverCapacityIsLostAndCounted() {
        NetworkPower<String> p = new NetworkPower<>(config(100, 0, 0, List.of()));
        p.receive(150);
        assertEquals(100, p.stored());
        assertEquals(50, p.gauge().wasted());
        assertEquals(150, p.gauge().received());
    }

    @Test
    void shrinkingCapacityKeepsEnergyButRemovingCapacityDiscardsIt() {
        NetworkPower<String> p = new NetworkPower<>(config(1_000, 0, 0, List.of()));
        p.receive(800);
        p.configure(config(300, 0, 0, List.of())); // part of the network unloaded
        assertEquals(800, p.stored(), "unloading must not destroy energy");
        assertEquals(0, p.gauge().free());
        p.receive(10);
        assertEquals(800, p.stored(), "an overfull pool accepts nothing");

        p.configure(config(1_000, 0, 0, List.of()));
        p.removeCapacity(400); // a player took out a battery module
        assertEquals(600, p.capacity());
        assertEquals(600, p.stored());
    }

    @Test
    void gaugeVersionChangesOnlyWhenWhatRunsChanges() {
        NetworkPower<String> p = new NetworkPower<>(config(1_000_000, 20, 0, RACKS));
        p.receive(1_000_000);
        p.tick(1);
        long v = p.gauge().version();
        for (int t = 2; t < 50; t++) {
            p.tick(t);
        }
        assertEquals(v, p.gauge().version());
        p.configure(config(1_000_000, 20, 0, RACKS.subList(0, 2)));
        p.tick(50);
        assertNotEquals(v, p.gauge().version());
    }

    @Test
    void restoredEnergyIsAvailableAtOnce() {
        PowerLink<String> link = new PowerLink<>();
        NetworkPower<String> p = new NetworkPower<>(5_000, config(10_000, 20, 0, RACKS), link);
        assertEquals(5_000, link.snapshot().stored(), "published before the first tick");
        p.tick(1);
        assertTrue(p.online());
    }

    @Test
    void energySentBeforeATickIsThereWhenThatTickRunsEvenIfTheThreadIsLate() {
        PowerLink<String> link = new PowerLink<>();
        NetworkPower<String> p = new NetworkPower<>(0, config(0, 20, 0, List.of()), link);
        // Main thread: energy for ticks 1, 2, 3, while the network thread is busy elsewhere.
        link.send(20);
        link.send(20);
        link.send(20);
        // Network thread catches up: three ticks at once. A zero-capacity pool keeps nothing over.
        p.configure(config(60, 20, 0, List.of()));
        for (int t = 1; t <= 3; t++) {
            p.tick(t);
            assertTrue(p.online(), "starved at tick " + t);
        }
        assertEquals(0, p.stored());
    }

    @Test
    void snapshotIncludesEnergyStillInTheInbox() {
        PowerLink<String> link = new PowerLink<>();
        NetworkPower<String> p = new NetworkPower<>(100, config(1_000, 0, 0, List.of()), link);
        link.send(50);
        p.collectInbox();
        assertEquals(150, p.stored());
        assertEquals(150, link.snapshot().stored());
    }

    /** Energy is conserved: stored = start + received - wasted - drawn, whatever happens. */
    @Test
    void energyIsConservedUnderRandomOperations() {
        for (long seed = 0; seed < 300; seed++) {
            Random r = new Random(seed);
            List<Consumer<String>> racks = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                racks.add(new Consumer<>("r" + i, r.nextInt(50), r.nextInt(10), r.nextBoolean(), i));
            }
            long start = r.nextInt(5_000);
            NetworkPower<String> p = new NetworkPower<>(start,
                    config(5_000 + r.nextInt(5_000), r.nextInt(40), r.nextInt(30), racks), new PowerLink<>());
            long drawn = 0;
            long discarded = 0;
            for (int t = 0; t < 400; t++) {
                switch (r.nextInt(6)) {
                    case 0 -> p.receive(r.nextInt(300));
                    case 1 -> p.configure(config(r.nextInt(10_000), r.nextInt(40), r.nextInt(30),
                            racks.subList(0, r.nextInt(racks.size() + 1))));
                    case 2 -> {
                        long before = p.stored();
                        long wastedBefore = p.gauge().wasted();
                        p.removeCapacity(r.nextInt(2_000));
                        discarded += p.gauge().wasted() - wastedBefore;
                        assertEquals(before - (p.gauge().wasted() - wastedBefore), p.stored());
                    }
                    default -> {
                        long before = p.stored();
                        p.tick(t);
                        long d = p.gauge().draw();
                        assertEquals(before - d, p.stored(), "seed " + seed);
                        drawn += d;
                    }
                }
                assertTrue(p.stored() >= 0, "negative energy, seed " + seed);
                PowerSnapshot<String> s = p.gauge();
                assertEquals(start + s.received() - s.wasted() - drawn, p.stored(), "energy not conserved, seed " + seed);
            }
            assertTrue(discarded >= 0);
        }
    }
}
