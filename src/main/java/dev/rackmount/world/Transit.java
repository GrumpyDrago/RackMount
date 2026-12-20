package dev.rackmount.world;

import dev.rackmount.core.storage.NetworkStorage;
import dev.rackmount.storage.ChemicalKey;
import dev.rackmount.storage.FluidKey;
import dev.rackmount.storage.ItemKey;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Things in transit between the world and a network (DESIGN.md §14.3): items, fluids (mB) and
 * chemicals (mB), by key. Immutable once made, so it can cross to the network thread and back.
 */
record Transit(Map<ItemKey, Long> items, Map<FluidKey, Long> fluids, Map<ChemicalKey, Long> chemicals) {

    static final Transit EMPTY = new Transit(Map.of(), Map.of(), Map.of());

    Transit {
        items = positive(items);
        fluids = positive(fluids);
        chemicals = positive(chemicals);
    }

    static Transit ofFluids(Map<FluidKey, Long> fluids, Map<ChemicalKey, Long> chemicals) {
        return new Transit(Map.of(), fluids, chemicals);
    }

    boolean isEmpty() {
        return items.isEmpty() && fluids.isEmpty() && chemicals.isEmpty();
    }

    long total() {
        return sum(items) + sum(fluids) + sum(chemicals);
    }

    /** On the network thread: stores what fits and returns the rest. */
    Transit storeInto(RackNetwork n) {
        return new Transit(store(n.accessibleItems(), items), store(n.accessibleFluids(), fluids),
                store(n.accessibleChemicals(), chemicals));
    }

    private static <K> Map<K, Long> store(Optional<NetworkStorage<K>> storage, Map<K, Long> in) {
        Map<K, Long> left = new LinkedHashMap<>();
        in.forEach((k, v) -> {
            long stored = storage.map(s -> StorageOps.insertUpTo(s, k, v)).orElse(0L);
            if (v - stored > 0) {
                left.put(k, v - stored);
            }
        });
        return left;
    }

    private static <K> Map<K, Long> positive(Map<K, Long> in) {
        Map<K, Long> out = new LinkedHashMap<>();
        in.forEach((k, v) -> {
            if (v != null && v > 0) {
                out.merge(k, v, Long::sum);
            }
        });
        return java.util.Collections.unmodifiableMap(out);
    }

    private static long sum(Map<?, Long> m) {
        long n = 0;
        for (long v : m.values()) {
            n += v;
        }
        return n;
    }
}
