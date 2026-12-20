package dev.rackmount.core.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Disabled units (rack without power, DESIGN.md §6.4) and change tracking for terminals (§14.4). */
class StorageEnableAndTrackingTest {

    static final TestKey A = new TestKey("a");
    static final TestKey B = new TestKey("b");

    final NetworkStorage<TestKey> net = new NetworkStorage<>();
    final List<StorageUnit<TestKey>> units = new ArrayList<>();
    final List<Reservation<TestKey>> handed = new ArrayList<>();

    StorageUnit<TestKey> mount(Map<TestKey, Long> contents, boolean enabled) {
        StorageUnit<TestKey> u = StorageUnit.restore(UUID.randomUUID(), 1_000, 10, contents);
        units.add(u);
        assertTrue(net.mount(u, 0, enabled));
        return u;
    }

    @AfterEach
    void invariantsHold() {
        StorageInvariants.check(net, units, handed, List.of(A, B), "after test");
    }

    @Test
    void disabledUnitIsInvisibleButKeepsItsItems() {
        StorageUnit<TestKey> u = mount(Map.of(A, 50L), false);
        assertEquals(0, net.available(A));
        assertEquals(Map.of(), net.availableSnapshot());
        StorageTransaction<TestKey> tx = net.begin();
        assertNull(tx.reserveExtract(A, 1), "extracted from a disabled unit");
        assertEquals(50, u.stored(A));
        assertTrue(net.setEnabled(u.id(), true));
        assertEquals(50, net.available(A));
    }

    @Test
    void disabledUnitTakesNoInserts() {
        mount(Map.of(), false);
        StorageTransaction<TestKey> tx = net.begin();
        Reservation<TestKey> r = tx.reserveInsertUpTo(A, 10);
        handed.add(r);
        assertEquals(0, r.amount());
        tx.commit();
    }

    @Test
    void disablingDropsReservationsHeldInTheUnit() {
        StorageUnit<TestKey> first = mount(Map.of(A, 30L), true);
        mount(Map.of(A, 20L), true);
        StorageTransaction<TestKey> tx = net.begin();
        Reservation<TestKey> r = tx.reserveExtract(A, 40);
        handed.add(r);
        assertNotNull(r);
        net.setEnabled(first.id(), false);
        assertEquals(10, r.amount(), "only the part in the enabled unit is still held");
        assertEquals(10, r.commit());
        assertEquals(30, first.stored(A), "the disabled unit kept its items");
        tx.commit();
    }

    @Test
    void disabledUnitsAreStillListedForSaving() {
        StorageUnit<TestKey> u = mount(Map.of(A, 5L), false);
        assertEquals(List.of(u), List.copyOf(net.units()));
        assertTrue(net.unmount(u.id()).isPresent());
        assertFalse(u.isMounted());
    }

    @Test
    void trackingReportsEveryChangedKeyIncludingRemovals() {
        StorageUnit<TestKey> u = mount(Map.of(A, 10L, B, 4L), true);
        StorageView<TestKey> view = new StorageView<>();
        view.reset(net.startTracking());
        assertEquals(Map.of(A, 10L, B, 4L), view.asMap());

        StorageTransaction<TestKey> tx = net.begin();
        Reservation<TestKey> r = tx.reserveExtract(B, 4);
        handed.add(r);
        Map<TestKey, Long> delta = net.drainChanges();
        assertEquals(Map.of(B, 0L), delta, "a reserved stack is no longer available");
        view.apply(delta);
        r.rollback();
        view.apply(net.drainChanges());
        assertEquals(Map.of(A, 10L, B, 4L), view.asMap());

        net.setEnabled(u.id(), false);
        view.apply(net.drainChanges());
        assertEquals(Map.of(), view.asMap(), "a disabled rack's items leave the terminal");
        net.setEnabled(u.id(), true);
        view.apply(net.drainChanges());
        assertEquals(net.availableSnapshot(), view.asMap());
        assertEquals(Map.of(), net.drainChanges(), "nothing changed since the last drain");
    }

    @Test
    void untrackedStorageCollectsNothing() {
        mount(Map.of(A, 10L), true);
        StorageTransaction<TestKey> tx = net.begin();
        handed.add(tx.reserveExtract(A, 3));
        tx.commit();
        assertFalse(net.isTracking());
        assertEquals(Map.of(), net.drainChanges());
        net.startTracking();
        net.stopTracking();
        StorageTransaction<TestKey> tx2 = net.begin();
        handed.add(tx2.reserveExtract(A, 3));
        tx2.commit();
        assertEquals(Map.of(), net.drainChanges(), "stopped tracking still collected changes");
    }
}
