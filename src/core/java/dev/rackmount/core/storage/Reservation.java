package dev.rackmount.core.storage;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A reservation handle (DESIGN.md §8.3): items held for extraction, or space held for insertion.
 *
 * <p>Reserved items stay in storage but cannot be reserved by anyone else; reserved space is not
 * visible to anyone until committed. The handle is tied to specific storage units. If one of them
 * is unmounted (rack broken, chunk unloaded) the reservation shrinks; {@link #amount()} always
 * says what is still held, and {@link #commit(long)} returns what actually moved.
 */
public final class Reservation<K> {

    public enum Kind {
        /** Items leave storage on commit. */
        EXTRACT,
        /** Items enter storage on commit. */
        INSERT
    }

    private final NetworkStorage<K> network;
    private final K key;
    private final Kind kind;
    /** Allocation per unit, in the order commits use them (extract: lowest priority first; insert: highest first). */
    private final Map<StorageUnit<K>, Long> allocations = new LinkedHashMap<>();
    private boolean open = true;

    Reservation(NetworkStorage<K> network, K key, Kind kind) {
        this.network = network;
        this.key = key;
        this.kind = kind;
    }

    public K key() {
        return key;
    }

    public Kind kind() {
        return kind;
    }

    public boolean isOpen() {
        return open;
    }

    /** Amount currently held; 0 once closed. */
    public long amount() {
        long sum = 0;
        for (long a : allocations.values()) {
            sum += a;
        }
        return sum;
    }

    /** Commits the whole reservation. Returns the amount moved. */
    public long commit() {
        return commit(Long.MAX_VALUE);
    }

    /**
     * Commits at most {@code max} and releases the rest (e.g. an export where the target only took
     * part of the stack). Returns the amount moved: for EXTRACT, the caller now holds exactly that
     * many; for INSERT, the caller must hand over exactly that many and keep the rest.
     */
    public long commit(long max) {
        requireOpen();
        if (max < 0) {
            throw new IllegalArgumentException("max must be >= 0: " + max);
        }
        long remaining = max;
        long moved = 0;
        for (Map.Entry<StorageUnit<K>, Long> e : allocations.entrySet()) {
            long allocated = e.getValue();
            long take = Math.min(remaining, allocated);
            if (take > 0) {
                network.commitAllocation(e.getKey(), key, kind, take);
            }
            if (allocated - take > 0) {
                network.releaseAllocation(e.getKey(), key, kind, allocated - take);
            }
            remaining -= take;
            moved += take;
        }
        close();
        return moved;
    }

    /** Releases everything held. */
    public void rollback() {
        requireOpen();
        releaseAll();
        close();
    }

    // ---- package-private ------------------------------------------------------------------------

    void addAllocation(StorageUnit<K> unit, long amount) {
        allocations.merge(unit, amount, Long::sum);
    }

    void releaseAll() {
        allocations.forEach((unit, amount) -> network.releaseAllocation(unit, key, kind, amount));
        allocations.clear();
    }

    /** Drops the part held in {@code unit}, which is being unmounted. */
    void dropUnit(StorageUnit<K> unit) {
        Long amount = allocations.remove(unit);
        if (amount != null) {
            network.releaseAllocation(unit, key, kind, amount);
        }
    }

    Map<StorageUnit<K>, Long> allocations() {
        return allocations;
    }

    private void close() {
        allocations.clear();
        open = false;
        network.closed(this);
    }

    private void requireOpen() {
        if (!open) {
            throw new IllegalStateException("reservation already closed");
        }
    }

    @Override
    public String toString() {
        return "Reservation[" + kind + " " + amount() + " " + key + (open ? "" : ", closed") + "]";
    }
}
