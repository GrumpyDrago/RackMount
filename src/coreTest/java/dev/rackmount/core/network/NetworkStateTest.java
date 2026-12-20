package dev.rackmount.core.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.rackmount.core.power.NetworkPower;
import dev.rackmount.core.power.PowerAllocator;
import dev.rackmount.core.power.PowerLink;
import dev.rackmount.core.storage.StorageUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Storage follows rack power (DESIGN.md §6.4): a rack without power makes its storage inaccessible. */
class NetworkStateTest {

    static final String HIGH = "high-rack";
    static final String LOW = "low-rack";

    static NetworkPower.Config<String> config(long lowDraw) {
        return new NetworkPower.Config<>(1_000_000, 5, List.of(
                new PowerAllocator.Consumer<>(HIGH, 10, 9, false, 0),
                new PowerAllocator.Consumer<>(LOW, lowDraw, 1, false, 1)), 0);
    }

    static StorageUnit<String> unit(String item, long amount) {
        return StorageUnit.restore(UUID.randomUUID(), 1_000, 10, Map.of(item, amount));
    }

    NetworkState<String, String, String> network(long energy, long lowDraw) {
        return new NetworkState<>(1, null, new NetworkPower<>(energy, config(lowDraw), new PowerLink<>()));
    }

    @Test
    void unitsFollowTheirRacksPower() {
        NetworkState<String, String, String> s = network(100_000, 10);
        StorageUnit<String> inHigh = unit("iron", 5);
        StorageUnit<String> inLow = unit("gold", 7);
        StorageUnit<String> water = unit("water", 1000);
        assertTrue(s.mountItems(inHigh, 0, HIGH));
        assertTrue(s.mountItems(inLow, 0, LOW));
        assertTrue(s.mountFluids(water, 0, LOW));
        assertEquals(0, s.items().available("iron"), "nothing is powered before the first tick");

        s.tick(1);
        assertEquals(5, s.items().available("iron"));
        assertEquals(7, s.items().available("gold"));
        assertEquals(1000, s.fluids().available("water"));

        // The low-priority rack now needs more than the pool has: it shuts down, the other stays.
        s.power().configure(config(10_000_000));
        s.tick(2);
        assertEquals(5, s.items().available("iron"));
        assertEquals(0, s.items().available("gold"), "storage of an unpowered rack is still accessible");
        assertEquals(0, s.fluids().available("water"));
        assertEquals(7, inLow.stored("gold"), "an unpowered rack lost items");
        assertEquals(1000, water.stored("water"));

        s.power().configure(config(10));
        s.tick(3);
        assertEquals(7, s.items().available("gold"), "storage did not come back with power");
        assertEquals(1000, s.fluids().available("water"));
    }

    @Test
    void networkWithoutPowerHidesEverythingAndKeepsIt() {
        NetworkState<String, String, String> s = network(3, 10); // less than the infrastructure draw
        StorageUnit<String> loose = unit("iron", 5);
        assertTrue(s.mountItems(loose, 0, null));
        s.tick(1);
        assertTrue(s.accessibleItems().isEmpty());
        assertEquals(0, s.items().available("iron"));
        assertEquals(Map.of("iron", 5L), s.snapshot().itemUnits().get(loose.id()), "unpowered storage not saved");
    }

    @Test
    void unitWithoutRackNeedsOnlyTheNetwork() {
        NetworkState<String, String, String> s = network(100_000, 10_000_000);
        StorageUnit<String> loose = unit("iron", 5);
        assertTrue(s.mountItems(loose, 0, null));
        s.tick(1);
        assertEquals(5, s.items().available("iron"));
    }

    @Test
    void movingAUnitToAnotherRackFollowsThatRack() {
        NetworkState<String, String, String> s = network(100_000, 10_000_000);
        StorageUnit<String> u = unit("iron", 5);
        assertTrue(s.mountItems(u, 0, HIGH));
        s.tick(1);
        assertEquals(5, s.items().available("iron"));
        s.updateUnit(u.id(), LOW, 3);
        assertEquals(0, s.items().available("iron"), "unit in an unpowered rack still enabled");
        s.updateUnit(u.id(), HIGH, 3);
        assertEquals(5, s.items().available("iron"));
    }

    @Test
    void anIdIsMountedOnceAcrossItemsAndFluids() {
        NetworkState<String, String, String> s = network(100_000, 10);
        StorageUnit<String> u = unit("iron", 5);
        assertTrue(s.mountItems(u, 0, HIGH));
        StorageUnit<String> copy = StorageUnit.restore(u.id(), 1_000, 10, Map.of("water", 1L));
        assertFalse(s.mountFluids(copy, 0, HIGH), "same id mounted twice");
        assertTrue(s.unmountItems(u.id()).isPresent());
        assertTrue(s.mountFluids(copy, 0, HIGH));
        assertTrue(s.unmountItems(u.id()).isEmpty());
        assertTrue(s.unmountFluids(u.id()).isPresent());
    }
}
