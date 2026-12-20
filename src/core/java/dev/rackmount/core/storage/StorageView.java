package dev.rackmount.core.storage;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * A read-only copy of what a network has available, kept up to date by change sets from
 * {@link NetworkStorage#drainChanges()} (DESIGN.md §14.4). Used by the main thread (one per
 * network with open terminals) and by the client (one per open terminal).
 *
 * <p>Not thread-safe: belongs to the thread that applies the changes.
 */
public final class StorageView<K> {

    private final Map<K, Long> amounts = new HashMap<>();

    /** Replaces everything with {@code full}. */
    public void reset(Map<K, Long> full) {
        amounts.clear();
        apply(full);
    }

    /** Applies a change set: each key's new amount, 0 (or less) meaning gone. */
    public void apply(Map<K, Long> delta) {
        delta.forEach((key, amount) -> {
            if (amount > 0) {
                amounts.put(key, amount);
            } else {
                amounts.remove(key);
            }
        });
    }

    public void clear() {
        amounts.clear();
    }

    public long amount(K key) {
        return amounts.getOrDefault(key, 0L);
    }

    public int size() {
        return amounts.size();
    }

    /** Live, unmodifiable view of the contents. */
    public Map<K, Long> asMap() {
        return Collections.unmodifiableMap(amounts);
    }
}
