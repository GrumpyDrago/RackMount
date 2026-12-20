package dev.rackmount.core.storage;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * All storage units mounted in one network, plus an index of totals per key (DESIGN.md §8).
 *
 * <p>Inserts go to the highest-priority unit that accepts the key (within equal priority, units
 * that already hold the key first, then mount order). Extracts come from the lowest priority first
 * (then mount order). One unit id can be mounted only once (§8.2, "ID conflict").
 *
 * <p>Not thread-safe: owned by one network thread (CLAUDE.md rule 2). Other threads must use
 * {@link #availableSnapshot()} copies handed over by that thread.
 *
 * @param <K> the key type; one NetworkStorage per resource kind (items, fluids, ...)
 */
public final class NetworkStorage<K> {

    private static final class Mount<K> {
        final StorageUnit<K> unit;
        int priority;
        final long sequence;

        Mount(StorageUnit<K> unit, int priority, long sequence) {
            this.unit = unit;
            this.priority = priority;
            this.sequence = sequence;
        }
    }

    /** Index entry over mounted units. Pending inserts are not visible until committed. */
    private static final class Totals {
        long stored;
        long reservedOut;
    }

    private final Map<UUID, Mount<K>> mounts = new HashMap<>();
    private final Map<K, Totals> index = new HashMap<>();
    private final Set<Reservation<K>> openReservations = new LinkedHashSet<>();
    private List<Mount<K>> insertOrder = List.of();
    private List<Mount<K>> extractOrder = List.of();
    private long nextSequence;

    // ---- mounting ------------------------------------------------------------------------------

    /**
     * Mounts a unit. Returns false, changing nothing, if this unit is already mounted anywhere or a
     * unit with the same id is mounted here (the rack then shows "ID conflict").
     */
    public boolean mount(StorageUnit<K> unit, int priority) {
        Objects.requireNonNull(unit, "unit");
        if (unit.isMounted() || mounts.containsKey(unit.id())) {
            return false;
        }
        unit.mountedIn = this;
        mounts.put(unit.id(), new Mount<>(unit, priority, nextSequence++));
        unit.slots().forEach((key, slot) -> {
            Totals t = index.computeIfAbsent(key, k -> new Totals());
            t.stored = Math.addExact(t.stored, slot.stored);
        });
        reorder();
        return true;
    }

    /**
     * Unmounts a unit (rack broken, chunk unloaded, server removed). Open reservations lose the part
     * held in this unit; the unit keeps all its items.
     */
    public Optional<StorageUnit<K>> unmount(UUID id) {
        Mount<K> mount = mounts.get(id);
        if (mount == null) {
            return Optional.empty();
        }
        StorageUnit<K> unit = mount.unit;
        for (Reservation<K> r : List.copyOf(openReservations)) {
            r.dropUnit(unit);
        }
        unit.slots().forEach((key, slot) -> {
            if (slot.reservedOut != 0 || slot.pendingIn != 0) {
                throw new IllegalStateException("reservation left in unmounted unit " + id);
            }
            Totals t = index.get(key);
            t.stored -= slot.stored;
            removeIfEmpty(key, t);
        });
        mounts.remove(id);
        unit.mountedIn = null;
        reorder();
        return Optional.of(unit);
    }

    public boolean setPriority(UUID id, int priority) {
        Mount<K> mount = mounts.get(id);
        if (mount == null) {
            return false;
        }
        mount.priority = priority;
        reorder();
        return true;
    }

    public boolean isMounted(UUID id) {
        return mounts.containsKey(id);
    }

    public Collection<StorageUnit<K>> units() {
        List<StorageUnit<K>> list = new ArrayList<>(mounts.size());
        for (Mount<K> m : extractOrder) {
            list.add(m.unit);
        }
        return List.copyOf(list);
    }

    // ---- queries -------------------------------------------------------------------------------

    /** Total stored in mounted units, including amounts reserved for extraction. */
    public long stored(K key) {
        Totals t = index.get(key);
        return t == null ? 0 : t.stored;
    }

    /** Stored amount that no one has reserved. */
    public long available(K key) {
        Totals t = index.get(key);
        return t == null ? 0 : t.stored - t.reservedOut;
    }

    /** Immutable copy of every key with an available amount > 0 (for terminals and the planner). */
    public Map<K, Long> availableSnapshot() {
        Map<K, Long> copy = new HashMap<>();
        index.forEach((key, t) -> {
            long available = t.stored - t.reservedOut;
            if (available > 0) {
                copy.put(key, available);
            }
        });
        return Map.copyOf(copy);
    }

    public int openReservationCount() {
        return openReservations.size();
    }

    // ---- transactions --------------------------------------------------------------------------

    public StorageTransaction<K> begin() {
        return new StorageTransaction<>(this);
    }

    /** Reserves as much as possible, up to {@code amount}. */
    Reservation<K> allocate(K key, Reservation.Kind kind, long amount) {
        Reservation<K> r = new Reservation<>(this, key, kind);
        openReservations.add(r);
        long remaining = amount;
        if (kind == Reservation.Kind.EXTRACT) {
            for (Mount<K> m : extractOrder) {
                if (remaining == 0) {
                    break;
                }
                long take = Math.min(remaining, m.unit.extractable(key));
                if (take > 0) {
                    m.unit.reserveOut(key, take);
                    index.get(key).reservedOut += take;
                    r.addAllocation(m.unit, take);
                    remaining -= take;
                }
            }
        } else {
            for (Mount<K> m : insertCandidates(key)) {
                if (remaining == 0) {
                    break;
                }
                long take = Math.min(remaining, m.unit.insertable(key));
                if (take > 0) {
                    m.unit.reserveIn(key, take);
                    r.addAllocation(m.unit, take);
                    remaining -= take;
                }
            }
        }
        return r;
    }

    void commitAllocation(StorageUnit<K> unit, K key, Reservation.Kind kind, long amount) {
        if (kind == Reservation.Kind.EXTRACT) {
            unit.commitOut(key, amount);
            Totals t = index.get(key);
            t.reservedOut -= amount;
            t.stored -= amount;
            removeIfEmpty(key, t);
        } else {
            unit.commitIn(key, amount);
            Totals t = index.computeIfAbsent(key, k -> new Totals());
            t.stored = Math.addExact(t.stored, amount);
        }
    }

    void releaseAllocation(StorageUnit<K> unit, K key, Reservation.Kind kind, long amount) {
        if (kind == Reservation.Kind.EXTRACT) {
            unit.releaseOut(key, amount);
            Totals t = index.get(key);
            t.reservedOut -= amount;
            removeIfEmpty(key, t);
        } else {
            unit.releaseIn(key, amount);
        }
    }

    void closed(Reservation<K> r) {
        openReservations.remove(r);
    }

    // ---- ordering ------------------------------------------------------------------------------

    /** Highest priority first; within a priority, units already holding the key first. */
    private List<Mount<K>> insertCandidates(K key) {
        List<Mount<K>> result = new ArrayList<>(insertOrder.size());
        int i = 0;
        while (i < insertOrder.size()) {
            int priority = insertOrder.get(i).priority;
            int end = i;
            while (end < insertOrder.size() && insertOrder.get(end).priority == priority) {
                end++;
            }
            for (int j = i; j < end; j++) {
                if (insertOrder.get(j).unit.hasKey(key)) {
                    result.add(insertOrder.get(j));
                }
            }
            for (int j = i; j < end; j++) {
                if (!insertOrder.get(j).unit.hasKey(key)) {
                    result.add(insertOrder.get(j));
                }
            }
            i = end;
        }
        return result;
    }

    private void reorder() {
        Comparator<Mount<K>> bySequence = Comparator.comparingLong(m -> m.sequence);
        Comparator<Mount<K>> byPriority = Comparator.comparingInt(m -> m.priority);
        List<Mount<K>> all = new ArrayList<>(mounts.values());
        all.sort(byPriority.reversed().thenComparing(bySequence));
        insertOrder = List.copyOf(all);
        all.sort(byPriority.thenComparing(bySequence));
        extractOrder = List.copyOf(all);
    }

    private void removeIfEmpty(K key, Totals t) {
        if (t.stored == 0 && t.reservedOut == 0) {
            index.remove(key);
        }
    }
}
