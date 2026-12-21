package dev.rackmount.core.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Infinite storage units (DESIGN.md §8.2): an endless supply of one key that takes no inserts. */
class InfiniteStorageTest {

    static final TestKey WATER = new TestKey("water");
    static final TestKey STONE = new TestKey("stone");

    final NetworkStorage<TestKey> net = new NetworkStorage<>();
    final List<StorageUnit<TestKey>> units = new ArrayList<>();
    final List<Reservation<TestKey>> handed = new ArrayList<>();

    StorageUnit<TestKey> infinite(TestKey key, int priority) {
        StorageUnit<TestKey> u = StorageUnit.infinite(UUID.randomUUID(), key);
        units.add(u);
        assertTrue(net.mount(u, priority));
        return u;
    }

    StorageUnit<TestKey> normal(long capacity, int priority) {
        StorageUnit<TestKey> u = new StorageUnit<>(UUID.randomUUID(), capacity, 10);
        units.add(u);
        assertTrue(net.mount(u, priority));
        return u;
    }

    long extract(TestKey key, long amount) {
        StorageTransaction<TestKey> tx = net.begin();
        Reservation<TestKey> r = tx.reserveExtractUpTo(key, amount);
        handed.add(r);
        long n = r.commit();
        tx.commit();
        return n;
    }

    long insert(TestKey key, long amount) {
        StorageTransaction<TestKey> tx = net.begin();
        Reservation<TestKey> r = tx.reserveInsertUpTo(key, amount);
        handed.add(r);
        long n = r.commit();
        tx.commit();
        return n;
    }

    @AfterEach
    void invariantsHold() {
        StorageInvariants.check(net, units, handed, List.of(WATER, STONE), "after test");
    }

    @Test
    void extractingNeverUsesItUp() {
        StorageUnit<TestKey> u = infinite(WATER, 0);
        assertEquals(StorageUnit.INFINITE, net.available(WATER));
        for (int i = 0; i < 100; i++) {
            assertEquals(1_000_000, extract(WATER, 1_000_000));
        }
        assertEquals(StorageUnit.INFINITE, net.available(WATER));
        assertEquals(StorageUnit.INFINITE, u.stored(WATER));
        assertEquals(StorageUnit.INFINITE, u.storedTotal());
    }

    @Test
    void itTakesNoInserts() {
        infinite(WATER, 9); // highest priority: inserts would try it first
        assertEquals(0, insert(WATER, 500));
        assertEquals(0, insert(STONE, 500));
        StorageUnit<TestKey> real = normal(1_000, 0);
        assertEquals(500, insert(WATER, 500));
        assertEquals(500, real.stored(WATER), "water went to the real unit");
        assertEquals(StorageUnit.INFINITE + 500, net.available(WATER));
    }

    @Test
    void itHasNothingToSave() {
        StorageUnit<TestKey> u = infinite(WATER, 0);
        extract(WATER, 123);
        assertEquals(Map.of(), u.contents());
    }

    @Test
    void realUnitsEmptyFirstAtLowerPriority() {
        StorageUnit<TestKey> real = normal(1_000, 0);
        infinite(WATER, 5); // extracts come from the lowest priority first
        insert(WATER, 300);
        extract(WATER, 200);
        assertEquals(100, real.stored(WATER));
    }

    @Test
    void rolledBackExtractsReleaseTheReservation() {
        infinite(STONE, 0);
        StorageTransaction<TestKey> tx = net.begin();
        Reservation<TestKey> r = tx.reserveExtract(STONE, 64);
        handed.add(r);
        assertEquals(StorageUnit.INFINITE - 64, net.available(STONE));
        tx.rollback();
        assertEquals(StorageUnit.INFINITE, net.available(STONE));
    }

    @Test
    void manyInfiniteUnitsDoNotOverflow() {
        for (int i = 0; i < 64; i++) {
            infinite(WATER, 0);
        }
        assertEquals(64 * StorageUnit.INFINITE, net.available(WATER));
        assertEquals(10, extract(WATER, 10));
    }

    @Test
    void unmountingRemovesTheSupply() {
        StorageUnit<TestKey> u = infinite(WATER, 0);
        net.unmount(u.id());
        assertEquals(0, net.available(WATER));
        assertNull(net.availableSnapshot().get(WATER));
        assertEquals(0, extract(WATER, 10));
    }
}
