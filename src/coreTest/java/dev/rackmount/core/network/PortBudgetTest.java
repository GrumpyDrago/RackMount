package dev.rackmount.core.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class PortBudgetTest {

    // The shipped defaults (DESIGN.md §11).
    static final PortBudget.Config DEFAULTS = new PortBudget.Config(16, 128, 96);

    static PortBudget.Consumer<String> rack(String id, int cost, int priority, long addedAt) {
        return new PortBudget.Consumer<>(id, cost, priority, addedAt);
    }

    @Test
    void defaultCapacities() {
        assertEquals(16, PortBudget.capacity(DEFAULTS, 0));
        assertEquals(144, PortBudget.capacity(DEFAULTS, 1));
        assertEquals(12_304, PortBudget.capacity(DEFAULTS, 96));
    }

    @Test
    void switchesBeyondTheMaximumAddNothing() {
        PortBudget.Allocation<String> a = PortBudget.allocate(DEFAULTS, 100, List.of());
        assertEquals(12_304, a.capacity());
        assertEquals(96, a.switchesCounted());
        assertEquals(4, a.switchesIgnored());
    }

    @Test
    void everythingFitsWhenThereIsRoom() {
        PortBudget.Allocation<String> a = PortBudget.allocate(DEFAULTS, 0,
                List.of(rack("a", 1, 5, 0), rack("b", 2, 5, 1)));
        assertEquals(3, a.used());
        assertEquals(Set.of("a", "b"), a.enabled());
        assertEquals(Set.of(), a.disabled());
    }

    @Test
    void overCapacityDisablesLowestPriorityFirst() {
        PortBudget.Config small = new PortBudget.Config(2, 0, 0);
        PortBudget.Allocation<String> a = PortBudget.allocate(small, 0,
                List.of(rack("low", 1, 1, 0), rack("high", 1, 9, 1), rack("mid", 1, 5, 2)));
        assertEquals(Set.of("high", "mid"), a.enabled());
        assertEquals(Set.of("low"), a.disabled());
    }

    @Test
    void equalPriorityDisablesTheMostRecentlyAddedFirst() {
        PortBudget.Config small = new PortBudget.Config(2, 0, 0);
        PortBudget.Allocation<String> a = PortBudget.allocate(small, 0,
                List.of(rack("newest", 1, 5, 30), rack("oldest", 1, 5, 10), rack("middle", 1, 5, 20)));
        assertEquals(Set.of("oldest", "middle"), a.enabled());
        assertEquals(Set.of("newest"), a.disabled());
    }

    @Test
    void lessImportantRacksNeverSkipAheadOfMoreImportantOnes() {
        // 3 ports: "big" (priority 9, cost 2) fits, "medium" (priority 5, cost 2) does not;
        // "tiny" (priority 1, cost 1) would fit, but stays off because a more important rack is off.
        PortBudget.Config small = new PortBudget.Config(3, 0, 0);
        PortBudget.Allocation<String> a = PortBudget.allocate(small, 0,
                List.of(rack("big", 2, 9, 0), rack("medium", 2, 5, 1), rack("tiny", 1, 1, 2)));
        assertEquals(Set.of("big"), a.enabled());
        assertEquals(Set.of("medium", "tiny"), a.disabled());
    }

    @Test
    void breakingASwitchRackDisablesRacks() {
        PortBudget.Config cfg = new PortBudget.Config(2, 2, 5);
        List<PortBudget.Consumer<String>> racks = List.of(
                rack("a", 1, 5, 0), rack("b", 1, 5, 1), rack("c", 1, 5, 2), rack("d", 1, 5, 3));
        assertEquals(4, PortBudget.allocate(cfg, 1, racks).enabled().size());
        PortBudget.Allocation<String> after = PortBudget.allocate(cfg, 0, racks);
        assertEquals(Set.of("a", "b"), after.enabled());
        assertEquals(Set.of("c", "d"), after.disabled());
    }

    @Test
    void invalidSettingsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new PortBudget.Config(-1, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> rack("x", -1, 5, 0));
    }
}
