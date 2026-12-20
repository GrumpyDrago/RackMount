package dev.rackmount.core.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;

/** Structural checks that must hold after every storage operation. */
final class StorageInvariants {

    private StorageInvariants() {
    }

    /**
     * @param units        every unit that exists, mounted or not
     * @param reservations every reservation handed out (open or closed)
     * @param keys         every key that may appear
     */
    static <K> void check(NetworkStorage<K> network, Collection<StorageUnit<K>> units,
                          Collection<Reservation<K>> reservations, Collection<K> keys, String context) {
        // Expected reserved counts per (unit, key), from the open reservations.
        Map<StorageUnit<K>, Map<K, Long>> expectedOut = new HashMap<>();
        Map<StorageUnit<K>, Map<K, Long>> expectedIn = new HashMap<>();
        int open = 0;
        for (Reservation<K> r : reservations) {
            if (!r.isOpen()) {
                assertEquals(0, r.amount(), context + ": closed reservation still holds something: " + r);
                continue;
            }
            open++;
            long sum = 0;
            for (Map.Entry<StorageUnit<K>, Long> e : r.allocations().entrySet()) {
                assertTrue(e.getValue() > 0, context + ": empty allocation in " + r);
                assertTrue(network.isMounted(e.getKey().id()), context + ": " + r + " holds an unmounted unit");
                assertTrue(network.isEnabled(e.getKey().id()), context + ": " + r + " holds a disabled unit");
                var target = r.kind() == Reservation.Kind.EXTRACT ? expectedOut : expectedIn;
                target.computeIfAbsent(e.getKey(), u -> new HashMap<>()).merge(r.key(), e.getValue(), Long::sum);
                sum += e.getValue();
            }
            assertEquals(sum, r.amount(), context + ": amount() disagrees with allocations of " + r);
        }
        assertEquals(open, network.openReservationCount(), context + ": open reservation count");

        Map<K, Long> mountedStored = new HashMap<>();
        Map<K, Long> mountedReserved = new HashMap<>();
        for (StorageUnit<K> unit : units) {
            long storedTotal = 0;
            long pendingTotal = 0;
            for (Map.Entry<K, StorageUnit.Slot> e : unit.slots().entrySet()) {
                K key = e.getKey();
                StorageUnit.Slot slot = e.getValue();
                assertTrue(slot.stored >= 0, context + ": negative stored " + key + " in " + unit);
                assertTrue(slot.pendingIn >= 0, context + ": negative pendingIn " + key + " in " + unit);
                assertTrue(slot.reservedOut >= 0 && slot.reservedOut <= slot.stored,
                        context + ": reservedOut out of range for " + key + " in " + unit);
                assertTrue(!slot.isEmpty(), context + ": empty slot kept for " + key + " in " + unit);
                long wantOut = expectedOut.getOrDefault(unit, Map.of()).getOrDefault(key, 0L);
                long wantIn = expectedIn.getOrDefault(unit, Map.of()).getOrDefault(key, 0L);
                assertEquals(wantOut, slot.reservedOut, context + ": reservedOut of " + key + " in " + unit
                        + " is not what the open reservations hold (counted twice or lost)");
                assertEquals(wantIn, slot.pendingIn, context + ": pendingIn of " + key + " in " + unit
                        + " is not what the open reservations hold");
                storedTotal += slot.stored;
                pendingTotal += slot.pendingIn;
                if (unit.isMounted() && network.isEnabled(unit.id())) {
                    mountedStored.merge(key, slot.stored, Long::sum);
                    mountedReserved.merge(key, slot.reservedOut, Long::sum);
                }
            }
            // Reservations may exist only for keys the unit has a slot for.
            for (K key : expectedOut.getOrDefault(unit, Map.of()).keySet()) {
                assertTrue(unit.slots().containsKey(key), context + ": reservation for missing slot " + key);
            }
            for (K key : expectedIn.getOrDefault(unit, Map.of()).keySet()) {
                assertTrue(unit.slots().containsKey(key), context + ": reservation for missing slot " + key);
            }
            assertEquals(storedTotal, unit.storedTotal(), context + ": storedTotal of " + unit);
            assertEquals(pendingTotal, unit.pendingInTotal(), context + ": pendingInTotal of " + unit);
            if (pendingTotal > 0) {
                assertTrue(storedTotal + pendingTotal <= unit.capacity(), context + ": over capacity " + unit);
            }
            assertEquals(unit.isMounted(), network.isMounted(unit.id()), context + ": mount state of " + unit);
        }

        for (K key : keys) {
            long stored = mountedStored.getOrDefault(key, 0L);
            long reserved = mountedReserved.getOrDefault(key, 0L);
            assertEquals(stored, network.stored(key), context + ": index stored for " + key);
            assertEquals(stored - reserved, network.available(key), context + ": index available for " + key);
            assertTrue(network.available(key) >= 0, context + ": negative available for " + key);
        }
    }
}
