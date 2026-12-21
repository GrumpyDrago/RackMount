package dev.rackmount.core.storage;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * The contents of one storage server (DESIGN.md §8.2): up to {@link #typeLimit()} distinct keys and
 * up to {@link #capacity()} units in total (items, or mB for fluids).
 *
 * <p>Contents change only through a {@link StorageTransaction} of the {@link NetworkStorage} the
 * unit is mounted in. Space reserved for pending inserts counts toward both limits, so a commit
 * can never overflow the unit. Not thread-safe: owned by one network thread (CLAUDE.md rule 2).
 *
 * <p>An <em>infinite</em> unit ({@link #infinite}) holds one key in an endless supply: it shows
 * {@link #INFINITE} of it, extracting never lowers that, it takes no inserts and it has nothing to
 * save (DESIGN.md §8.2, infinite servers).
 *
 * @param <K> the key type; must be immutable with value-based {@code equals}/{@code hashCode}
 */
public final class StorageUnit<K> {

    /** Per-key counters. Invariant: {@code 0 <= reservedOut <= stored}, {@code pendingIn >= 0}. */
    static final class Slot {
        long stored;
        long reservedOut;
        long pendingIn;

        boolean isEmpty() {
            return stored == 0 && pendingIn == 0;
        }
    }

    /** What an infinite unit shows of its key: large, but sums of many such units cannot overflow. */
    public static final long INFINITE = 1L << 50;

    private final UUID id;
    /** The key an infinite unit supplies, or null for a normal unit. */
    private K infinite;
    private final long capacity;
    private final int typeLimit;
    private final Map<K, Slot> slots = new HashMap<>();
    private long storedTotal;
    private long pendingInTotal;
    NetworkStorage<K> mountedIn;

    /** Creates an empty unit. Capacity and type limit come from config (CLAUDE.md rule 8). */
    public StorageUnit(UUID id, long capacity, int typeLimit) {
        this.id = Objects.requireNonNull(id, "id");
        if (capacity < 0) {
            throw new IllegalArgumentException("capacity must be >= 0: " + capacity);
        }
        if (typeLimit < 0) {
            throw new IllegalArgumentException("typeLimit must be >= 0: " + typeLimit);
        }
        this.capacity = capacity;
        this.typeLimit = typeLimit;
    }

    /**
     * Recreates a unit from saved contents. This is loading, not an item transfer.
     *
     * <p>Contents may exceed {@code capacity} or {@code typeLimit} (for example after the config
     * was lowered). Such a unit accepts no new inserts until extracts bring it back within limits;
     * nothing is deleted.
     */
    public static <K> StorageUnit<K> restore(UUID id, long capacity, int typeLimit, Map<K, Long> contents) {
        StorageUnit<K> unit = new StorageUnit<>(id, capacity, typeLimit);
        for (Map.Entry<K, Long> e : contents.entrySet()) {
            K key = Objects.requireNonNull(e.getKey(), "key");
            long amount = e.getValue();
            if (amount <= 0) {
                throw new IllegalArgumentException("saved amount must be > 0 for " + key + ": " + amount);
            }
            unit.slots.computeIfAbsent(key, k -> new Slot()).stored = amount;
            unit.storedTotal = Math.addExact(unit.storedTotal, amount);
        }
        return unit;
    }

    /** An infinite unit of {@code key} (capacity 0: it never takes an insert). */
    public static <K> StorageUnit<K> infinite(UUID id, K key) {
        StorageUnit<K> unit = new StorageUnit<>(id, 0, 0);
        unit.infinite = Objects.requireNonNull(key, "key");
        unit.slots.put(key, new Slot());
        unit.slots.get(key).stored = INFINITE;
        unit.storedTotal = INFINITE;
        return unit;
    }

    public boolean isInfinite() {
        return infinite != null;
    }

    public UUID id() {
        return id;
    }

    public long capacity() {
        return capacity;
    }

    public int typeLimit() {
        return typeLimit;
    }

    /** Amount of {@code key} stored, including any part reserved for extraction. */
    public long stored(K key) {
        Slot slot = slots.get(key);
        return slot == null ? 0 : slot.stored;
    }

    public long storedTotal() {
        return storedTotal;
    }

    /** Distinct keys stored or with space reserved for a pending insert. */
    public int typeCount() {
        return slots.size();
    }

    /** Immutable copy of the stored contents (what gets saved; nothing for an infinite unit). */
    public Map<K, Long> contents() {
        if (infinite != null) {
            return Map.of();
        }
        Map<K, Long> copy = new HashMap<>();
        slots.forEach((key, slot) -> {
            if (slot.stored > 0) {
                copy.put(key, slot.stored);
            }
        });
        return Map.copyOf(copy);
    }

    public boolean isMounted() {
        return mountedIn != null;
    }

    // ---- package-private: used by NetworkStorage and Reservation only ------------------------

    Map<K, Slot> slots() {
        return slots;
    }

    long pendingInTotal() {
        return pendingInTotal;
    }

    boolean hasKey(K key) {
        return slots.containsKey(key);
    }

    /** How much of {@code key} could be reserved for insertion right now. */
    long insertable(K key) {
        long free = capacity - storedTotal - pendingInTotal;
        if (free <= 0) {
            return 0;
        }
        if (!slots.containsKey(key) && slots.size() >= typeLimit) {
            return 0;
        }
        return free;
    }

    /** How much of {@code key} could be reserved for extraction right now. */
    long extractable(K key) {
        Slot slot = slots.get(key);
        return slot == null ? 0 : slot.stored - slot.reservedOut;
    }

    void reserveOut(K key, long amount) {
        Slot slot = slots.get(key);
        if (slot == null || amount > slot.stored - slot.reservedOut) {
            throw new IllegalStateException("not enough " + key + " to reserve " + amount);
        }
        slot.reservedOut += amount;
    }

    void releaseOut(K key, long amount) {
        Slot slot = requireSlot(key);
        if (amount > slot.reservedOut) {
            throw new IllegalStateException("releasing more " + key + " than reserved");
        }
        slot.reservedOut -= amount;
    }

    /** Removes reserved items from the unit. */
    void commitOut(K key, long amount) {
        Slot slot = requireSlot(key);
        if (amount > slot.reservedOut) {
            throw new IllegalStateException("committing more " + key + " than reserved");
        }
        slot.reservedOut -= amount;
        if (infinite != null) {
            return; // an endless supply: nothing is used up
        }
        slot.stored -= amount;
        storedTotal -= amount;
        cleanUp(key, slot);
    }

    void reserveIn(K key, long amount) {
        if (amount > insertable(key)) {
            throw new IllegalStateException("no space to reserve " + amount + " of " + key);
        }
        slots.computeIfAbsent(key, k -> new Slot()).pendingIn += amount;
        pendingInTotal += amount;
    }

    void releaseIn(K key, long amount) {
        Slot slot = requireSlot(key);
        if (amount > slot.pendingIn) {
            throw new IllegalStateException("releasing more " + key + " space than reserved");
        }
        slot.pendingIn -= amount;
        pendingInTotal -= amount;
        cleanUp(key, slot);
    }

    /** Turns reserved space into stored items. */
    void commitIn(K key, long amount) {
        Slot slot = requireSlot(key);
        if (amount > slot.pendingIn) {
            throw new IllegalStateException("committing more " + key + " than space reserved");
        }
        slot.pendingIn -= amount;
        pendingInTotal -= amount;
        slot.stored += amount;
        storedTotal += amount;
    }

    private Slot requireSlot(K key) {
        Slot slot = slots.get(key);
        if (slot == null) {
            throw new IllegalStateException("no slot for " + key);
        }
        return slot;
    }

    private void cleanUp(K key, Slot slot) {
        if (slot.isEmpty()) {
            slots.remove(key);
        }
    }

    @Override
    public String toString() {
        return "StorageUnit[" + id + ", " + storedTotal + "/" + capacity + ", " + slots.size() + "/" + typeLimit + " types]";
    }
}
