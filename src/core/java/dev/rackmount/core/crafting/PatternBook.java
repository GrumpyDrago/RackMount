package dev.rackmount.core.crafting;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The patterns of one network, by what they make (DESIGN.md §9.1). Immutable: built on the main
 * thread and handed to the planner as part of its snapshot.
 */
public final class PatternBook<K, D> {

    /** Highest priority first, then lowest order. */
    private static final Comparator<Pattern<?, ?>> ORDER =
            Comparator.<Pattern<?, ?>>comparingInt(Pattern::priority).reversed().thenComparingLong(Pattern::order);

    private final List<Pattern<K, D>> all;
    private final Map<K, List<Pattern<K, D>>> byOutput;

    public PatternBook(Collection<Pattern<K, D>> patterns) {
        List<Pattern<K, D>> sorted = new ArrayList<>(patterns);
        sorted.sort(ORDER);
        this.all = List.copyOf(sorted);
        Map<K, List<Pattern<K, D>>> map = new HashMap<>();
        for (Pattern<K, D> p : all) {
            for (K out : p.outputs().keySet()) {
                map.computeIfAbsent(out, k -> new ArrayList<>()).add(p);
            }
        }
        map.replaceAll((k, v) -> List.copyOf(v));
        this.byOutput = Map.copyOf(map);
    }

    public static <K, D> PatternBook<K, D> empty() {
        return new PatternBook<>(List.of());
    }

    /** Patterns that make {@code key}, best first. */
    public List<Pattern<K, D>> producing(K key) {
        return byOutput.getOrDefault(key, List.of());
    }

    /** Every item some pattern makes (what a Terminal offers to craft). */
    public Set<K> craftable() {
        return byOutput.keySet();
    }

    public List<Pattern<K, D>> all() {
        return all;
    }

    public int size() {
        return all.size();
    }
}
