package dev.rackmount.core.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Property-based dupe test (DESIGN.md §15 Phase 1, CLAUDE.md rule 5).
 *
 * <p>Runs random operation sequences from fixed seeds and checks after every step that:
 * <ul>
 *   <li>for every key, items in all units (mounted or not) plus items held by callers never change
 *       (nothing is duplicated or destroyed);</li>
 *   <li>no count is negative, limits hold, and every reserved count is backed by exactly one open
 *       reservation ({@link StorageInvariants}).</li>
 * </ul>
 * A failure names its seed; rerun that seed alone to reproduce it exactly.
 */
class StorageDupePropertyTest {

    private static final int SEEDS = 1000;
    private static final int STEPS = 400;
    private static final List<TestKey> KEYS = List.of(
            new TestKey("k0"), new TestKey("k1"), new TestKey("k2"), new TestKey("k3"), new TestKey("k4"));

    @Test
    void randomOperationsNeverDuplicateOrLoseItems() {
        for (long seed = 0; seed < SEEDS; seed++) {
            try {
                new Run(seed).execute();
            } catch (AssertionError | RuntimeException e) {
                fail("seed " + seed + " failed: " + e.getMessage(), e);
            }
        }
    }

    private static final class Run {
        final Random rnd;
        final NetworkStorage<TestKey> net = new NetworkStorage<>();
        final List<StorageUnit<TestKey>> units = new ArrayList<>();
        final List<StorageTransaction<TestKey>> transactions = new ArrayList<>();
        final List<Reservation<TestKey>> reservations = new ArrayList<>();
        /** Items held outside storage (players, machines, chests). */
        final Map<TestKey, Long> outside = new HashMap<>();
        /** Per key: storage + outside. Must never change. */
        final Map<TestKey, Long> total = new HashMap<>();
        /** What a terminal would show, built only from tracked changes (null until tracking starts). */
        StorageView<TestKey> view;

        Run(long seed) {
            rnd = new Random(seed);
        }

        void execute() {
            setUp();
            check("setup");
            for (int step = 0; step < STEPS; step++) {
                String op = step();
                check("step " + step + " (" + op + ")");
            }
            // Finish: close everything, then the totals must still match.
            for (StorageTransaction<TestKey> tx : transactions) {
                if (tx.isOpen()) {
                    tx.rollback();
                }
            }
            check("final rollback");
            assertEquals(0, net.openReservationCount(), "reservations left open");
        }

        void setUp() {
            for (TestKey key : KEYS) {
                outside.put(key, (long) rnd.nextInt(300));
            }
            int unitCount = 1 + rnd.nextInt(6);
            for (int i = 0; i < unitCount; i++) {
                long capacity = rnd.nextInt(250);
                int typeLimit = rnd.nextInt(4);
                StorageUnit<TestKey> unit;
                if (rnd.nextInt(3) == 0) {
                    // Saved contents, sometimes beyond the current limits.
                    Map<TestKey, Long> contents = new HashMap<>();
                    for (TestKey key : KEYS) {
                        if (rnd.nextInt(3) == 0) {
                            contents.put(key, 1L + rnd.nextInt(120));
                        }
                    }
                    unit = StorageUnit.restore(UUID.randomUUID(), capacity, typeLimit, contents);
                } else {
                    unit = new StorageUnit<>(UUID.randomUUID(), capacity, typeLimit);
                }
                units.add(unit);
                if (rnd.nextInt(5) != 0) {
                    assertTrue(net.mount(unit, rnd.nextInt(4)));
                }
            }
            for (TestKey key : KEYS) {
                long inUnits = 0;
                for (StorageUnit<TestKey> u : units) {
                    inUnits += u.stored(key);
                }
                total.put(key, inUnits + outside.get(key));
            }
        }

        String step() {
            int choice = rnd.nextInt(15);
            switch (choice) {
                case 13 -> {
                    List<StorageUnit<TestKey>> mounted = units.stream().filter(StorageUnit::isMounted).toList();
                    StorageUnit<TestKey> u = pick(mounted);
                    if (u == null) {
                        return "enable (none)";
                    }
                    boolean on = rnd.nextBoolean();
                    assertTrue(net.setEnabled(u.id(), on));
                    return on ? "enable" : "disable";
                }
                case 14 -> {
                    if (view == null || rnd.nextInt(4) == 0) {
                        view = new StorageView<>();
                        view.reset(net.startTracking());
                        return "start tracking";
                    }
                    return "tracking";
                }
                case 0, 1 -> {
                    if (openTransactions().size() < 5) {
                        transactions.add(net.begin());
                    }
                    return "begin";
                }
                case 2 -> {
                    return reserveExtract(true);
                }
                case 3 -> {
                    return reserveExtract(false);
                }
                case 4 -> {
                    return reserveInsert(true);
                }
                case 5 -> {
                    return reserveInsert(false);
                }
                case 6, 7 -> {
                    Reservation<TestKey> r = pick(openReservations());
                    if (r == null) {
                        return "commit reservation (none)";
                    }
                    long max = rnd.nextInt(3) == 0 ? Long.MAX_VALUE : rnd.nextInt((int) Math.min(r.amount() + 10, 1000));
                    long held = r.amount();
                    long moved = r.commit(max);
                    assertEquals(Math.min(max, held), moved, "commit moved the wrong amount");
                    applyMove(r, moved);
                    return "commit " + moved + "/" + held + " " + r.kind() + " " + r.key();
                }
                case 8 -> {
                    Reservation<TestKey> r = pick(openReservations());
                    if (r != null) {
                        r.rollback();
                    }
                    return "rollback reservation";
                }
                case 9 -> {
                    StorageTransaction<TestKey> tx = pick(openTransactions());
                    if (tx == null) {
                        return "commit tx (none)";
                    }
                    List<Reservation<TestKey>> toCommit = new ArrayList<>();
                    List<Long> amounts = new ArrayList<>();
                    for (Reservation<TestKey> r : tx.reservations()) {
                        if (r.isOpen()) {
                            toCommit.add(r);
                            amounts.add(r.amount());
                        }
                    }
                    tx.commit();
                    for (int i = 0; i < toCommit.size(); i++) {
                        applyMove(toCommit.get(i), amounts.get(i));
                    }
                    return "commit tx";
                }
                case 10 -> {
                    StorageTransaction<TestKey> tx = pick(openTransactions());
                    if (tx != null) {
                        tx.rollback();
                    }
                    return "rollback tx";
                }
                case 11 -> {
                    List<StorageUnit<TestKey>> mounted = units.stream().filter(StorageUnit::isMounted).toList();
                    StorageUnit<TestKey> u = pick(mounted);
                    if (u != null) {
                        assertTrue(net.unmount(u.id()).isPresent());
                    }
                    return "unmount";
                }
                default -> {
                    List<StorageUnit<TestKey>> unmounted = units.stream().filter(u -> !u.isMounted()).toList();
                    StorageUnit<TestKey> u = pick(unmounted);
                    if (u != null) {
                        assertTrue(net.mount(u, rnd.nextInt(4), rnd.nextInt(4) != 0));
                    } else {
                        StorageUnit<TestKey> m = pick(units);
                        if (m != null) {
                            net.setPriority(m.id(), rnd.nextInt(4));
                        }
                    }
                    return "mount/priority";
                }
            }
        }

        String reserveExtract(boolean exact) {
            StorageTransaction<TestKey> tx = pick(openTransactions());
            if (tx == null) {
                return "extract (no tx)";
            }
            TestKey key = pick(KEYS);
            long amount = 1 + rnd.nextInt(150);
            long availableBefore = net.available(key);
            Reservation<TestKey> r = exact ? tx.reserveExtract(key, amount) : tx.reserveExtractUpTo(key, amount);
            if (r == null) {
                assertTrue(exact && availableBefore < amount, "exact extract failed although enough was available");
                assertEquals(StorageTransaction.State.FAILED, tx.state());
                for (Reservation<TestKey> other : tx.reservations()) {
                    assertTrue(!other.isOpen(), "failed transaction left a reservation open");
                }
                return "extract failed";
            }
            reservations.add(r);
            assertEquals(Math.min(amount, availableBefore), r.amount(), "extract reserved the wrong amount");
            return "extract " + r.amount() + " " + key;
        }

        String reserveInsert(boolean exact) {
            StorageTransaction<TestKey> tx = pick(openTransactions());
            if (tx == null) {
                return "insert (no tx)";
            }
            TestKey key = pick(KEYS);
            // A caller can only offer items it actually holds and has not already offered.
            long free = outside.get(key) - earmarkedForInsert(key);
            if (free <= 0) {
                return "insert (nothing to offer)";
            }
            long amount = 1 + rnd.nextInt((int) Math.min(free, 150));
            Reservation<TestKey> r = exact ? tx.reserveInsert(key, amount) : tx.reserveInsertUpTo(key, amount);
            if (r == null) {
                assertEquals(StorageTransaction.State.FAILED, tx.state());
                return "insert failed";
            }
            reservations.add(r);
            assertTrue(r.amount() <= amount, "insert reserved more than asked");
            if (exact) {
                assertEquals(amount, r.amount());
            }
            return "insert " + r.amount() + " " + key;
        }

        void applyMove(Reservation<TestKey> r, long moved) {
            long delta = r.kind() == Reservation.Kind.EXTRACT ? moved : -moved;
            outside.merge(r.key(), delta, Long::sum);
        }

        long earmarkedForInsert(TestKey key) {
            long sum = 0;
            for (Reservation<TestKey> r : reservations) {
                if (r.isOpen() && r.kind() == Reservation.Kind.INSERT && r.key().equals(key)) {
                    sum += r.amount();
                }
            }
            return sum;
        }

        void check(String context) {
            StorageInvariants.check(net, units, reservations, KEYS, context);
            if (view != null) {
                view.apply(net.drainChanges());
                assertEquals(net.availableSnapshot(), view.asMap(), context + ": terminal view drifted from storage");
            }
            for (TestKey key : KEYS) {
                long inUnits = 0;
                for (StorageUnit<TestKey> u : units) {
                    inUnits += u.stored(key);
                }
                long out = outside.get(key);
                assertTrue(out >= 0, context + ": callers hold a negative amount of " + key);
                assertTrue(earmarkedForInsert(key) <= out, context + ": more offered for insert than held");
                assertEquals(total.get(key), inUnits + out, context + ": " + key + " was duplicated or destroyed");
            }
        }

        List<StorageTransaction<TestKey>> openTransactions() {
            return transactions.stream().filter(StorageTransaction::isOpen).toList();
        }

        List<Reservation<TestKey>> openReservations() {
            return reservations.stream().filter(Reservation::isOpen).toList();
        }

        <T> T pick(List<T> list) {
            return list.isEmpty() ? null : list.get(rnd.nextInt(list.size()));
        }
    }

    @Test
    void harnessDetectsADupe() {
        // Sanity check that the conservation check is not vacuous: fake a dupe and expect a failure.
        Run run = new Run(42);
        run.setUp();
        run.outside.merge(KEYS.get(0), 1L, Long::sum);
        AssertionError error = null;
        try {
            run.check("faked dupe");
        } catch (AssertionError e) {
            error = e;
        }
        assertNotNull(error, "a duplicated item went unnoticed");
    }
}
