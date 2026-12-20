package dev.rackmount.core.crafting;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * Plans a crafting request (DESIGN.md §9.3 step 2) against a read-only snapshot: what storage
 * has, the network's patterns and the targets (server types) its machines offer. Pure: it runs on a
 * planner thread and never touches the world (CLAUDE.md rule 1).
 *
 * <p>Depth first: each needed item comes first from what earlier crafts made in excess, then from
 * storage, then from the best pattern that makes it (patterns whose target the network has come
 * first, then by priority). The requested item itself is always crafted, never taken from storage.
 * An item needed again while it is being planned is a cycle. Planning also stops past
 * {@code maxDepth} nested patterns or the time budget.
 */
public final class Planner<K, D> {

    /** Limits from config (DESIGN.md §9.3, §11). {@code clock} in nanoseconds. */
    public record Limits(int maxDepth, long budgetNanos, LongSupplier clock) {
        public Limits {
            if (maxDepth < 1 || budgetNanos < 0) {
                throw new IllegalArgumentException("bad limits");
            }
        }

        public static Limits of(int maxDepth, long budgetMillis) {
            return new Limits(maxDepth, budgetMillis * 1_000_000L, System::nanoTime);
        }
    }

    /** Thrown inside the planner to stop it. */
    private static final class Stop extends RuntimeException {
        final CraftPlan.Status status;

        Stop(CraftPlan.Status status) {
            super(null, null, false, false);
            this.status = status;
        }
    }

    private final PatternBook<K, D> book;
    private final Set<String> targets;
    private final Limits limits;
    private final Map<K, Long> stock;
    private final Map<K, Long> surplus = new HashMap<>();
    private final Map<K, Long> fromStorage = new LinkedHashMap<>();
    private final Map<K, Long> produced = new LinkedHashMap<>();
    private final Map<K, Long> missing = new LinkedHashMap<>();
    private final Set<String> missingTargets = new LinkedHashSet<>();
    private final Map<Pattern<K, D>, Long> steps = new LinkedHashMap<>();
    private final Deque<K> path = new ArrayDeque<>();
    private final long deadline;
    private boolean cycle;
    private int calls;

    private Planner(Map<K, Long> stock, PatternBook<K, D> book, Set<String> targets, Limits limits) {
        this.stock = new HashMap<>(stock);
        this.book = book;
        this.targets = targets;
        this.limits = limits;
        this.deadline = limits.clock().getAsLong() + limits.budgetNanos();
    }

    /**
     * Plans crafting {@code amount} of {@code target}.
     *
     * @param stock   available amounts in storage (not reserved by anyone)
     * @param targets the targets the network's machines offer
     */
    public static <K, D> CraftPlan<K, D> plan(K target, long amount, Map<K, Long> stock, PatternBook<K, D> book,
                                              Set<String> targets, Limits limits) {
        if (amount <= 0) {
            throw new IllegalArgumentException("amount must be > 0: " + amount);
        }
        if (book.producing(target).isEmpty()) {
            return CraftPlan.failed(target, amount, CraftPlan.Status.NO_PATTERN);
        }
        Planner<K, D> p = new Planner<>(stock, book, targets, limits);
        try {
            p.craft(target, amount, 0);
        } catch (Stop stop) {
            return CraftPlan.failed(target, amount, stop.status);
        } catch (ArithmeticException overflow) {
            return CraftPlan.failed(target, amount, CraftPlan.Status.TOO_COMPLEX);
        }
        return p.result(target, amount);
    }

    private CraftPlan<K, D> result(K target, long amount) {
        CraftPlan.Status status = cycle ? CraftPlan.Status.CYCLE
                : !missing.isEmpty() || !missingTargets.isEmpty() ? CraftPlan.Status.MISSING
                : CraftPlan.Status.OK;
        List<CraftPlan.Step<K, D>> list = new ArrayList<>();
        steps.forEach((pattern, crafts) -> list.add(new CraftPlan.Step<>(pattern, crafts)));
        long size = 0;
        for (long v : fromStorage.values()) {
            size = Math.addExact(size, v);
        }
        for (long v : produced.values()) {
            size = Math.addExact(size, v);
        }
        return new CraftPlan<>(target, amount, status, list, fromStorage, produced, missing, missingTargets, size);
    }

    /** {@code amount} of {@code key} is needed by a craft at {@code depth}. */
    private void need(K key, long amount, int depth) {
        tick();
        long left = amount - take(surplus, key, amount);
        long stored = take(stock, key, left);
        if (stored > 0) {
            fromStorage.merge(key, stored, Math::addExact);
            left -= stored;
        }
        if (left > 0) {
            craft(key, left, depth);
        }
    }

    /** Makes {@code amount} of {@code key} with a pattern (or records it as missing). */
    private void craft(K key, long amount, int depth) {
        Pattern<K, D> pattern = choose(key);
        if (pattern == null) {
            missing.merge(key, amount, Math::addExact);
            return;
        }
        if (path.contains(key)) {
            cycle = true;
            missing.merge(key, amount, Math::addExact);
            return;
        }
        if (depth >= limits.maxDepth()) {
            throw new Stop(CraftPlan.Status.TOO_DEEP);
        }
        if (!targets.contains(pattern.target())) {
            missingTargets.add(pattern.target());
        }
        long per = pattern.makes(key);
        long crafts = Math.addExact(amount, per - 1) / per;
        path.push(key);
        for (Map.Entry<K, Long> in : pattern.inputs().entrySet()) {
            need(in.getKey(), Math.multiplyExact(in.getValue(), crafts), depth + 1);
        }
        path.pop();
        steps.merge(pattern, crafts, Math::addExact);
        for (Map.Entry<K, Long> out : pattern.outputs().entrySet()) {
            long made = Math.multiplyExact(out.getValue(), crafts);
            produced.merge(out.getKey(), made, Math::addExact);
            surplus.merge(out.getKey(), made, Math::addExact);
        }
        take(surplus, key, amount);
    }

    /** The best pattern for {@code key}: one the network can run first, then by priority. */
    private Pattern<K, D> choose(K key) {
        List<Pattern<K, D>> options = book.producing(key);
        for (Pattern<K, D> p : options) {
            if (targets.contains(p.target())) {
                return p;
            }
        }
        return options.isEmpty() ? null : options.get(0);
    }

    private static <K> long take(Map<K, Long> from, K key, long amount) {
        if (amount <= 0) {
            return 0;
        }
        long have = from.getOrDefault(key, 0L);
        long n = Math.min(have, amount);
        if (n > 0) {
            if (have == n) {
                from.remove(key);
            } else {
                from.put(key, have - n);
            }
        }
        return n;
    }

    private void tick() {
        if ((++calls & 63) == 0 && limits.clock().getAsLong() > deadline) {
            throw new Stop(CraftPlan.Status.TOO_COMPLEX);
        }
    }
}
