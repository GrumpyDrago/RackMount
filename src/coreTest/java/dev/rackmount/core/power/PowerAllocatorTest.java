package dev.rackmount.core.power;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.rackmount.core.power.PowerAllocator.Consumer;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class PowerAllocatorTest {

    private static Consumer<String> rack(String id, long draw, int priority, boolean critical, long addedAt) {
        return new Consumer<>(id, draw, priority, critical, addedAt);
    }

    private static PowerAllocator.Plan<String> plan(long available, long infra, List<Consumer<String>> racks) {
        return PowerAllocator.plan(available, infra, racks, id -> true);
    }

    @Test
    void infrastructureIsAllOrNothing() {
        var racks = List.of(rack("a", 1, 9, true, 0));
        PowerAllocator.Plan<String> p = plan(29, 30, racks);
        assertFalse(p.online());
        assertEquals(0, p.draw(), "an unpowered network draws nothing");
        assertEquals(Set.of(), p.powered());

        p = plan(30, 30, racks);
        assertTrue(p.online());
        assertEquals(30, p.draw());
        assertEquals(Set.of(), p.powered(), "nothing left for racks");
    }

    @Test
    void enoughEnergyPowersEverything() {
        var racks = List.of(rack("a", 10, 5, false, 0), rack("b", 20, 1, false, 1), rack("c", 5, 9, true, 2));
        PowerAllocator.Plan<String> p = plan(1_000, 20, racks);
        assertEquals(Set.of("a", "b", "c"), p.powered());
        assertEquals(55, p.draw());
    }

    @Test
    void lowestPriorityShutsDownFirst() {
        var racks = List.of(rack("low", 10, 1, false, 0), rack("mid", 10, 5, false, 1), rack("high", 10, 9, false, 2));
        assertEquals(Set.of("high", "mid"), plan(20, 0, racks).powered());
        assertEquals(Set.of("high"), plan(19, 0, racks).powered());
        assertEquals(Set.of(), plan(9, 0, racks).powered());
    }

    @Test
    void criticalRacksOutlastEveryNonCriticalOne() {
        var racks = List.of(rack("normal9", 10, 9, false, 0), rack("critical0", 10, 0, true, 1),
                rack("critical5", 10, 5, true, 2));
        assertEquals(Set.of("critical5", "critical0"), plan(20, 0, racks).powered());
        assertEquals(Set.of("critical5"), plan(10, 0, racks).powered(),
                "among critical racks, priority decides");
    }

    @Test
    void tiesShutDownTheMostRecentFirst() {
        var racks = List.of(rack("newer", 10, 5, false, 7), rack("older", 10, 5, false, 3));
        assertEquals(Set.of("older"), plan(10, 0, racks).powered());
    }

    @Test
    void orderIsStrictACheapLessImportantRackDoesNotJumpTheQueue() {
        var racks = List.of(rack("big", 50, 9, false, 0), rack("cheap", 1, 1, false, 1));
        PowerAllocator.Plan<String> p = plan(40, 0, racks);
        assertEquals(Set.of(), p.powered(), "the cheap rack must not run while a more important one is off");
        assertEquals(0, p.draw());
    }

    @Test
    void aRackThatMayNotRestartKeepsItsShare() {
        var racks = List.of(rack("waiting", 10, 9, false, 0), rack("other", 10, 1, false, 1));
        PowerAllocator.Plan<String> p = PowerAllocator.plan(15, 0, racks, id -> !id.equals("waiting"));
        assertEquals(Set.of(), p.powered(), "the waiting rack's energy is set aside, not given away");
        assertEquals(0, p.draw());
        p = PowerAllocator.plan(20, 0, racks, id -> !id.equals("waiting"));
        assertEquals(Set.of("other"), p.powered());
        assertEquals(10, p.draw(), "the waiting rack is not paid for");
    }

    @Test
    void zeroDrawRacksRunWheneverTheNetworkIsOnline() {
        var racks = List.of(rack("free", 0, 0, false, 0));
        assertEquals(Set.of("free"), plan(5, 5, racks).powered());
        assertFalse(plan(4, 5, racks).isPowered("free"));
    }
}
