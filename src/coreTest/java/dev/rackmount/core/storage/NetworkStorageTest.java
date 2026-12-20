package dev.rackmount.core.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

class NetworkStorageTest {

    static final TestKey A = new TestKey("a");
    static final TestKey B = new TestKey("b");
    static final TestKey C = new TestKey("c");

    final NetworkStorage<TestKey> net = new NetworkStorage<>();
    final List<StorageUnit<TestKey>> units = new ArrayList<>();
    final List<Reservation<TestKey>> handed = new ArrayList<>();

    StorageUnit<TestKey> mount(long capacity, int types, int priority) {
        StorageUnit<TestKey> u = new StorageUnit<>(UUID.randomUUID(), capacity, types);
        units.add(u);
        assertTrue(net.mount(u, priority));
        return u;
    }

    Reservation<TestKey> track(Reservation<TestKey> r) {
        if (r != null) {
            handed.add(r);
        }
        return r;
    }

    void insert(TestKey key, long amount) {
        StorageTransaction<TestKey> tx = net.begin();
        assertNotNull(track(tx.reserveInsert(key, amount)));
        tx.commit();
    }

    @AfterEach
    void invariantsHold() {
        StorageInvariants.check(net, units, handed, List.of(A, B, C), "after test");
    }

    @Nested
    class InsertAndExtract {
        @Test
        void insertedItemsCanBeExtracted() {
            mount(100, 5, 0);
            insert(A, 30);
            assertEquals(30, net.stored(A));

            StorageTransaction<TestKey> tx = net.begin();
            Reservation<TestKey> r = track(tx.reserveExtract(A, 10));
            tx.commit();
            assertFalse(r.isOpen());
            assertEquals(20, net.stored(A));
            assertEquals(20, net.available(A));
        }

        @Test
        void commitReturnsTheAmountMoved() {
            mount(100, 5, 0);
            insert(A, 30);
            StorageTransaction<TestKey> tx = net.begin();
            Reservation<TestKey> r = track(tx.reserveExtract(A, 12));
            assertEquals(12, r.commit());
            tx.commit();
            assertEquals(18, net.stored(A));
        }

        @Test
        void insertSpreadsOverUnitsWhenOneIsFull() {
            StorageUnit<TestKey> u1 = mount(10, 5, 5);
            StorageUnit<TestKey> u2 = mount(10, 5, 1);
            insert(A, 15);
            assertEquals(10, u1.stored(A));
            assertEquals(5, u2.stored(A));
        }
    }

    @Nested
    class Reservations {
        @Test
        void reservedItemsStayStoredButAreNotAvailable() {
            mount(100, 5, 0);
            insert(A, 10);
            StorageTransaction<TestKey> tx = net.begin();
            track(tx.reserveExtract(A, 7));
            assertEquals(10, net.stored(A));
            assertEquals(3, net.available(A));

            StorageTransaction<TestKey> other = net.begin();
            assertNull(other.reserveExtract(A, 4));
            assertEquals(StorageTransaction.State.FAILED, other.state());
            tx.rollback();
        }

        @Test
        void rollbackMakesItemsAvailableAgain() {
            mount(100, 5, 0);
            insert(A, 10);
            StorageTransaction<TestKey> tx = net.begin();
            track(tx.reserveExtract(A, 10));
            assertEquals(0, net.available(A));
            tx.rollback();
            assertEquals(10, net.available(A));
            assertEquals(10, net.stored(A));
            assertEquals(StorageTransaction.State.ROLLED_BACK, tx.state());
        }

        @Test
        void exactExtractFailsWhenShortAndChangesNothing() {
            mount(100, 5, 0);
            insert(A, 5);
            StorageTransaction<TestKey> tx = net.begin();
            assertNull(tx.reserveExtract(A, 6));
            assertEquals(StorageTransaction.State.FAILED, tx.state());
            assertEquals(5, net.available(A));
            assertEquals(0, net.openReservationCount());
        }

        @Test
        void failedReservationReleasesEveryEarlierReservationInTheTransaction() {
            mount(100, 5, 0);
            insert(A, 10);
            insert(B, 10);
            StorageTransaction<TestKey> tx = net.begin();
            Reservation<TestKey> a = track(tx.reserveExtract(A, 10));
            Reservation<TestKey> space = track(tx.reserveInsert(C, 5));
            assertNull(tx.reserveExtract(B, 11));

            assertFalse(a.isOpen());
            assertFalse(space.isOpen());
            assertEquals(10, net.available(A));
            assertEquals(10, net.available(B));
            assertEquals(0, net.openReservationCount());
            assertThrows(IllegalStateException.class, () -> tx.reserveExtract(A, 1));
            assertThrows(IllegalStateException.class, tx::commit);
            tx.rollback(); // no-op on a failed transaction
        }

        @Test
        void upToReservesWhatIsAvailable() {
            mount(100, 5, 0);
            insert(A, 4);
            StorageTransaction<TestKey> tx = net.begin();
            Reservation<TestKey> r = track(tx.reserveExtractUpTo(A, 64));
            assertEquals(4, r.amount());
            Reservation<TestKey> none = track(tx.reserveExtractUpTo(B, 64));
            assertEquals(0, none.amount());
            tx.commit();
            assertEquals(0, net.stored(A));
            assertEquals(StorageTransaction.State.COMMITTED, tx.state());
        }

        @Test
        void twoPlayersExtractingTheLastItemOnlyOneGetsIt() {
            mount(100, 5, 0);
            insert(A, 1);
            StorageTransaction<TestKey> first = net.begin();
            StorageTransaction<TestKey> second = net.begin();
            Reservation<TestKey> r1 = track(first.reserveExtract(A, 1));
            Reservation<TestKey> r2 = second.reserveExtract(A, 1);
            assertNotNull(r1);
            assertNull(r2);
            first.commit();
            assertEquals(0, net.stored(A));
        }

        @Test
        void partialCommitReleasesTheRemainder() {
            mount(100, 5, 0);
            insert(A, 64);
            StorageTransaction<TestKey> tx = net.begin();
            Reservation<TestKey> r = track(tx.reserveExtract(A, 64));
            assertEquals(40, r.commit(40)); // the chest only took 40
            assertEquals(24, net.stored(A));
            assertEquals(24, net.available(A));
            tx.commit();
        }

        @Test
        void partialInsertCommitFreesTheUnusedSpace() {
            StorageUnit<TestKey> u = mount(100, 5, 0);
            StorageTransaction<TestKey> tx = net.begin();
            Reservation<TestKey> r = track(tx.reserveInsert(A, 50));
            assertEquals(20, r.commit(20));
            tx.commit();
            assertEquals(20, u.stored(A));
            assertEquals(0, u.pendingInTotal());
        }

        @Test
        void pendingInsertIsInvisibleUntilCommitted() {
            mount(100, 5, 0);
            StorageTransaction<TestKey> tx = net.begin();
            track(tx.reserveInsert(A, 10));
            assertEquals(0, net.stored(A));
            assertEquals(0, net.available(A));
            assertTrue(net.availableSnapshot().isEmpty());
            tx.commit();
            assertEquals(10, net.available(A));
        }

        @Test
        void closedHandlesCannotBeReused() {
            mount(100, 5, 0);
            insert(A, 10);
            StorageTransaction<TestKey> tx = net.begin();
            Reservation<TestKey> r = track(tx.reserveExtract(A, 5));
            r.commit();
            assertThrows(IllegalStateException.class, r::commit);
            assertThrows(IllegalStateException.class, r::rollback);
            tx.commit();
            assertThrows(IllegalStateException.class, tx::commit);
            assertThrows(IllegalStateException.class, () -> tx.reserveInsert(A, 1));
            assertEquals(5, net.stored(A));
        }
    }

    @Nested
    class Limits {
        @Test
        void typeLimitRefusesANewKey() {
            mount(100, 2, 0);
            insert(A, 1);
            insert(B, 1);
            StorageTransaction<TestKey> tx = net.begin();
            assertNull(tx.reserveInsert(C, 1));
            StorageTransaction<TestKey> more = net.begin();
            assertNotNull(track(more.reserveInsert(A, 5))); // existing types still accepted
            more.commit();
        }

        @Test
        void pendingInsertHoldsATypeSlot() {
            mount(100, 1, 0);
            StorageTransaction<TestKey> tx = net.begin();
            track(tx.reserveInsert(A, 1));
            StorageTransaction<TestKey> other = net.begin();
            assertNull(other.reserveInsert(B, 1));
            tx.rollback();
            StorageTransaction<TestKey> again = net.begin();
            assertNotNull(track(again.reserveInsert(B, 1)));
            again.commit();
        }

        @Test
        void extractingAllOfAKeyFreesItsTypeSlot() {
            StorageUnit<TestKey> u = mount(100, 1, 0);
            insert(A, 3);
            StorageTransaction<TestKey> tx = net.begin();
            track(tx.reserveExtract(A, 3));
            tx.commit();
            assertEquals(0, u.typeCount());
            insert(B, 1);
        }

        @Test
        void capacityCountsPendingInserts() {
            mount(10, 5, 0);
            StorageTransaction<TestKey> tx = net.begin();
            track(tx.reserveInsert(A, 8));
            StorageTransaction<TestKey> other = net.begin();
            assertNull(other.reserveInsert(B, 3));
            StorageTransaction<TestKey> fits = net.begin();
            Reservation<TestKey> r = track(fits.reserveInsertUpTo(B, 3));
            assertEquals(2, r.amount());
            fits.commit();
            tx.commit();
            assertEquals(10, net.stored(A) + net.stored(B));
        }

        @Test
        void insertFailsWithNoUnits() {
            StorageTransaction<TestKey> tx = net.begin();
            assertNull(tx.reserveInsert(A, 1));
        }

        @Test
        void unitOverItsLimitsAfterAConfigChangeKeepsItemsButAcceptsNoMore() {
            StorageUnit<TestKey> u = StorageUnit.restore(UUID.randomUUID(), 10, 1, Map.of(A, 15L, B, 2L));
            units.add(u);
            assertTrue(net.mount(u, 0));
            assertEquals(17, net.stored(A) + net.stored(B));
            StorageTransaction<TestKey> tx = net.begin();
            assertNull(tx.reserveInsert(A, 1));
            StorageTransaction<TestKey> out = net.begin();
            track(out.reserveExtract(A, 15));
            out.commit();
            assertEquals(2, u.storedTotal());
        }
    }

    @Nested
    class NoNegativeCounts {
        @Test
        void amountsMustBePositive() {
            mount(100, 5, 0);
            insert(A, 10);
            StorageTransaction<TestKey> tx = net.begin();
            assertThrows(IllegalArgumentException.class, () -> tx.reserveExtract(A, 0));
            assertThrows(IllegalArgumentException.class, () -> tx.reserveExtract(A, -5));
            assertThrows(IllegalArgumentException.class, () -> tx.reserveInsert(A, -1));
            assertThrows(IllegalArgumentException.class, () -> tx.reserveExtractUpTo(A, -1));
            Reservation<TestKey> r = track(tx.reserveExtract(A, 3));
            assertThrows(IllegalArgumentException.class, () -> r.commit(-1));
            tx.rollback();
            assertEquals(10, net.stored(A));
        }

        @Test
        void savedContentsMustBePositive() {
            UUID id = UUID.randomUUID();
            assertThrows(IllegalArgumentException.class, () -> StorageUnit.restore(id, 10, 5, Map.of(A, 0L)));
            assertThrows(IllegalArgumentException.class, () -> StorageUnit.restore(id, 10, 5, Map.of(A, -3L)));
            assertThrows(IllegalArgumentException.class, () -> new StorageUnit<TestKey>(id, -1, 5));
            assertThrows(IllegalArgumentException.class, () -> new StorageUnit<TestKey>(id, 10, -1));
        }

        @Test
        void cannotExtractMoreThanStoredEvenInPieces() {
            mount(100, 5, 0);
            insert(A, 5);
            StorageTransaction<TestKey> tx = net.begin();
            track(tx.reserveExtract(A, 3));
            track(tx.reserveExtract(A, 2));
            assertNull(tx.reserveExtract(A, 1));
            assertEquals(5, net.stored(A));
        }

        @Test
        void hugeAmountsDoNotOverflow() {
            mount(Long.MAX_VALUE, 5, 0);
            insert(A, Long.MAX_VALUE);
            assertEquals(Long.MAX_VALUE, net.stored(A));
            StorageTransaction<TestKey> tx = net.begin();
            assertNull(tx.reserveInsert(B, 1));
        }
    }

    @Nested
    class Priority {
        @Test
        void insertGoesToTheHighestPriorityUnit() {
            StorageUnit<TestKey> low = mount(100, 5, 1);
            StorageUnit<TestKey> high = mount(100, 5, 9);
            insert(A, 10);
            assertEquals(10, high.stored(A));
            assertEquals(0, low.stored(A));
        }

        @Test
        void extractTakesFromTheLowestPriorityUnitFirst() {
            StorageUnit<TestKey> high = mount(10, 5, 9);
            StorageUnit<TestKey> low = mount(100, 5, 1);
            insert(A, 15); // 10 in high, 5 in low
            StorageTransaction<TestKey> tx = net.begin();
            track(tx.reserveExtract(A, 6));
            tx.commit();
            assertEquals(0, low.stored(A));
            assertEquals(9, high.stored(A));
        }

        @Test
        void withinAPriorityUnitsAlreadyHoldingTheKeyComeFirst() {
            StorageUnit<TestKey> first = mount(100, 5, 5);
            StorageUnit<TestKey> second = mount(100, 5, 5);
            StorageTransaction<TestKey> seed = net.begin();
            track(seed.reserveInsert(B, 1)); // goes to first (mount order)
            seed.commit();
            assertTrue(net.setPriority(first.id(), 0));
            insert(A, 1); // second now outranks first
            assertTrue(net.setPriority(first.id(), 5));
            insert(A, 1);
            assertEquals(2, second.stored(A));
            assertEquals(0, first.stored(A));
        }
    }

    @Nested
    class Mounting {
        @Test
        void unmountShrinksOpenReservationsAndKeepsTheItems() {
            StorageUnit<TestKey> a = mount(10, 5, 0);
            StorageUnit<TestKey> b = mount(10, 5, 0);
            insert(A, 20); // 10 each
            StorageTransaction<TestKey> tx = net.begin();
            Reservation<TestKey> r = track(tx.reserveExtract(A, 20));
            net.unmount(a.id()); // rack broken mid-extract
            assertEquals(10, r.amount());
            assertEquals(10, r.commit());
            tx.commit();
            assertEquals(10, a.stored(A)); // still in the removed unit, not lost or duplicated
            assertEquals(0, b.stored(A));
            assertEquals(0, net.stored(A));
        }

        @Test
        void unmountShrinksInsertReservations() {
            StorageUnit<TestKey> a = mount(10, 5, 0);
            StorageTransaction<TestKey> tx = net.begin();
            Reservation<TestKey> r = track(tx.reserveInsert(A, 10));
            net.unmount(a.id());
            assertEquals(0, r.amount());
            assertEquals(0, r.commit()); // the caller keeps all 10
            tx.commit();
            assertEquals(0, a.storedTotal());
            assertEquals(0, a.typeCount());
        }

        @Test
        void remountedUnitIsVisibleAgain() {
            StorageUnit<TestKey> a = mount(10, 5, 0);
            insert(A, 4);
            net.unmount(a.id());
            assertEquals(0, net.stored(A));
            assertTrue(net.mount(a, 3));
            assertEquals(4, net.stored(A));
        }

        @Test
        void sameIdCannotBeMountedTwice() {
            StorageUnit<TestKey> a = mount(10, 5, 0);
            StorageUnit<TestKey> copy = new StorageUnit<>(a.id(), 10, 5); // creative copy
            assertFalse(net.mount(copy, 0));
            assertFalse(net.mount(a, 0));
            NetworkStorage<TestKey> other = new NetworkStorage<>();
            assertFalse(other.mount(a, 0)); // already mounted in another network
        }

        @Test
        void unmountingAnUnknownIdDoesNothing() {
            assertTrue(net.unmount(UUID.randomUUID()).isEmpty());
            assertFalse(net.setPriority(UUID.randomUUID(), 3));
        }
    }

    @Test
    void snapshotIsAnImmutableCopy() {
        mount(100, 5, 0);
        insert(A, 5);
        Map<TestKey, Long> snap = net.availableSnapshot();
        insert(A, 5);
        assertEquals(5L, snap.get(A));
        assertThrows(UnsupportedOperationException.class, () -> snap.put(B, 1L));
    }
}
