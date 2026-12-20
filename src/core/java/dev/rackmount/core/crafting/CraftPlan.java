package dev.rackmount.core.crafting;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What the planner worked out for one request (DESIGN.md §9.3 step 2): the crafts to run, what comes
 * from storage, what is missing. Immutable.
 *
 * @param fromStorage what the job takes out of storage when it starts
 * @param produced    what all crafts make together (including byproducts)
 * @param missing     what neither storage nor a pattern can provide
 * @param missingTargets targets (server types) patterns need that the network does not have
 * @param jobSize     items the job handles: everything taken from storage plus everything made
 */
public record CraftPlan<K, D>(K target, long amount, Status status, List<Step<K, D>> steps, Map<K, Long> fromStorage,
                              Map<K, Long> produced, Map<K, Long> missing, Set<String> missingTargets, long jobSize) {

    public enum Status {
        /** Everything is there: the job can start. */
        OK,
        /** Items or machines are missing. */
        MISSING,
        /** Nothing makes the requested item. */
        NO_PATTERN,
        /** A pattern needs (through other patterns) the item it makes, and storage has none. */
        CYCLE,
        /** Patterns nest deeper than {@code maxDepth}. */
        TOO_DEEP,
        /** Planning took longer than its time budget (or the amounts overflowed). */
        TOO_COMPLEX
    }

    /** {@code crafts} runs of {@code pattern}. */
    public record Step<K, D>(Pattern<K, D> pattern, long crafts) {
    }

    public CraftPlan {
        steps = List.copyOf(steps);
        fromStorage = Map.copyOf(fromStorage);
        produced = Map.copyOf(produced);
        missing = Map.copyOf(missing);
        missingTargets = Set.copyOf(missingTargets);
    }

    public boolean startable() {
        return status == Status.OK;
    }

    /** Every key the preview lists: taken, made or missing. */
    public Set<K> keys() {
        Set<K> keys = new LinkedHashSet<>(fromStorage.keySet());
        keys.addAll(produced.keySet());
        keys.addAll(missing.keySet());
        return keys;
    }

    /** A plan that failed before producing any steps. */
    static <K, D> CraftPlan<K, D> failed(K target, long amount, Status status) {
        return new CraftPlan<>(target, amount, status, List.of(), Map.of(), Map.of(), Map.of(), Set.of(), 0);
    }
}
