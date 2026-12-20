package dev.rackmount.core.crafting;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * One autocrafting pattern as the planner sees it (DESIGN.md §9.1): per craft it takes
 * {@code inputs} and gives {@code outputs}, on a machine that offers {@code target}.
 *
 * @param <K> item key
 * @param <D> what the game needs to run it (opaque here: the encoded pattern)
 * @param inputs   per craft, amount > 0 each
 * @param outputs  per craft, amount > 0 each; at least one
 * @param target   what runs it, e.g. a server type; compared with the network's targets
 * @param priority higher wins when several patterns make the same item
 * @param order    tie-break for equal priority (lower first), e.g. where the pattern sits
 */
public record Pattern<K, D>(Map<K, Long> inputs, Map<K, Long> outputs, String target, int priority, long order, D data) {

    public Pattern {
        inputs = copy(inputs, "input");
        outputs = copy(outputs, "output");
        if (outputs.isEmpty()) {
            throw new IllegalArgumentException("a pattern needs an output");
        }
        Objects.requireNonNull(target, "target");
    }

    private static <K> Map<K, Long> copy(Map<K, Long> in, String what) {
        Map<K, Long> out = new LinkedHashMap<>();
        in.forEach((k, v) -> {
            Objects.requireNonNull(k, what);
            if (v == null || v <= 0) {
                throw new IllegalArgumentException(what + " amount must be > 0: " + k + "=" + v);
            }
            out.merge(k, v, Long::sum);
        });
        return java.util.Collections.unmodifiableMap(out);
    }

    /** How many of {@code key} one craft gives (0 if none). */
    public long makes(K key) {
        return outputs.getOrDefault(key, 0L);
    }
}
