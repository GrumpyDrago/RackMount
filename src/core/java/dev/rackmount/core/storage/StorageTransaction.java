package dev.rackmount.core.storage;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * The only way items move in or out of a {@link NetworkStorage} (DESIGN.md §8.3, CLAUDE.md rule 5).
 *
 * <p>A transaction collects {@link Reservation}s for any number of keys. The exact variants are
 * all-or-nothing for the whole transaction: if one cannot be fully reserved, every reservation in
 * the transaction is released and the transaction becomes {@link State#FAILED}. The "up to"
 * variants reserve what is available and never fail.
 *
 * <p>Reservations may be committed one by one (also partially) while the transaction is open;
 * {@link #commit()} commits all that are still open.
 */
public final class StorageTransaction<K> {

    public enum State { OPEN, COMMITTED, ROLLED_BACK, FAILED }

    private final NetworkStorage<K> network;
    private final List<Reservation<K>> reservations = new ArrayList<>();
    private State state = State.OPEN;

    StorageTransaction(NetworkStorage<K> network) {
        this.network = network;
    }

    public State state() {
        return state;
    }

    public boolean isOpen() {
        return state == State.OPEN;
    }

    public List<Reservation<K>> reservations() {
        return Collections.unmodifiableList(reservations);
    }

    /** Reserves exactly {@code amount} for extraction, or fails the whole transaction and returns null. */
    public Reservation<K> reserveExtract(K key, long amount) {
        return reserve(key, amount, Reservation.Kind.EXTRACT, true);
    }

    /** Reserves up to {@code max} for extraction; the result may hold 0. */
    public Reservation<K> reserveExtractUpTo(K key, long max) {
        return reserve(key, max, Reservation.Kind.EXTRACT, false);
    }

    /** Reserves space for exactly {@code amount}, or fails the whole transaction and returns null. */
    public Reservation<K> reserveInsert(K key, long amount) {
        return reserve(key, amount, Reservation.Kind.INSERT, true);
    }

    /** Reserves space for up to {@code max}; the result may hold 0. */
    public Reservation<K> reserveInsertUpTo(K key, long max) {
        return reserve(key, max, Reservation.Kind.INSERT, false);
    }

    /** Commits every reservation that is still open, in full. */
    public void commit() {
        requireOpen();
        for (Reservation<K> r : reservations) {
            if (r.isOpen()) {
                r.commit();
            }
        }
        state = State.COMMITTED;
    }

    /** Releases every reservation that is still open. Does nothing if the transaction already failed. */
    public void rollback() {
        if (state == State.FAILED || state == State.ROLLED_BACK) {
            return;
        }
        requireOpen();
        releaseOpen();
        state = State.ROLLED_BACK;
    }

    private Reservation<K> reserve(K key, long amount, Reservation.Kind kind, boolean exact) {
        Objects.requireNonNull(key, "key");
        requireOpen();
        if (amount <= 0) {
            throw new IllegalArgumentException("amount must be > 0: " + amount);
        }
        Reservation<K> r = network.allocate(key, kind, amount);
        if (exact && r.amount() < amount) {
            r.rollback();
            releaseOpen();
            state = State.FAILED;
            return null;
        }
        reservations.add(r);
        return r;
    }

    private void releaseOpen() {
        for (Reservation<K> r : reservations) {
            if (r.isOpen()) {
                r.rollback();
            }
        }
    }

    private void requireOpen() {
        if (state != State.OPEN) {
            throw new IllegalStateException("transaction is " + state);
        }
    }
}
