package dev.rackmount.core.crafting;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * A running crafting job's items and progress (DESIGN.md §9.3 steps 5-6). Pure bookkeeping, owned by
 * one thread (the main thread in the game).
 *
 * <p>Every item of the job is in exactly one place: the buffer, or held by a claim (the inputs of a
 * batch that a machine is running). Inputs move from the buffer into a claim when the batch starts;
 * each finished craft destroys its share of the claim and adds the machine's actual outputs to the
 * buffer; releasing a claim puts what it still holds back. Nothing else adds items, so a job never
 * uses an item it was not given (DESIGN.md §9.4).
 */
public final class CraftJob<K, D> {

    /** One pattern of the job and how many crafts of it are still to finish. */
    public static final class Step<K, D> {
        private final Pattern<K, D> pattern;
        private long remaining;
        private long inFlight;

        Step(Pattern<K, D> pattern, long remaining) {
            this.pattern = pattern;
            this.remaining = remaining;
        }

        public Pattern<K, D> pattern() {
            return pattern;
        }

        /** Crafts not finished yet (including those running). */
        public long remaining() {
            return remaining;
        }

        /** Crafts running on machines now. */
        public long inFlight() {
            return inFlight;
        }

        /** Crafts not started yet. */
        public long waiting() {
            return remaining - inFlight;
        }
    }

    /** Inputs held for a batch of {@code ops} crafts of one step. */
    private static final class Claim<K> {
        final int step;
        final Map<K, Long> perCraft;
        final Map<K, Long> held;
        long opsLeft;

        Claim(int step, Map<K, Long> perCraft, Map<K, Long> held, long ops) {
            this.step = step;
            this.perCraft = perCraft;
            this.held = held;
            this.opsLeft = ops;
        }
    }

    private final long id;
    private final K target;
    private final long amount;
    private final List<Step<K, D>> steps = new ArrayList<>();
    private final Map<K, Long> buffer = new LinkedHashMap<>();
    private final Map<Long, Claim<K>> claims = new LinkedHashMap<>();
    private long totalCrafts;
    /** Items held, buffer and claims together, kept up to date by every change ({@link #heldCount()}). */
    private long held;
    /** Changes with every change to the job ({@link #version()}). */
    private long version;
    private long nextClaim = 1;
    private boolean cancelled;

    /**
     * @param remaining crafts still to finish per step (the plan's crafts for a new job)
     * @param buffer    items the job holds
     */
    public CraftJob(long id, K target, long amount, List<Pattern<K, D>> patterns, List<Long> remaining,
                    Map<K, Long> buffer, long totalCrafts, boolean cancelled) {
        if (patterns.size() != remaining.size()) {
            throw new IllegalArgumentException("one count per step");
        }
        this.id = id;
        this.target = Objects.requireNonNull(target, "target");
        this.amount = amount;
        for (int i = 0; i < patterns.size(); i++) {
            steps.add(new Step<>(patterns.get(i), Math.max(0, remaining.get(i))));
        }
        buffer.forEach((k, v) -> add(this.buffer, k, v));
        for (long v : this.buffer.values()) {
            held = Math.addExact(held, v);
        }
        this.totalCrafts = totalCrafts;
        this.cancelled = cancelled;
    }

    /** A new job for {@code plan}, holding what it took from storage. */
    public static <K, D> CraftJob<K, D> start(long id, CraftPlan<K, D> plan) {
        List<Pattern<K, D>> patterns = new ArrayList<>();
        List<Long> remaining = new ArrayList<>();
        long total = 0;
        for (CraftPlan.Step<K, D> s : plan.steps()) {
            patterns.add(s.pattern());
            remaining.add(s.crafts());
            total += s.crafts();
        }
        return new CraftJob<>(id, plan.target(), plan.amount(), patterns, remaining, plan.fromStorage(), total, false);
    }

    public long id() {
        return id;
    }

    public K target() {
        return target;
    }

    public long amount() {
        return amount;
    }

    public List<Step<K, D>> steps() {
        return Collections.unmodifiableList(steps);
    }

    public long totalCrafts() {
        return totalCrafts;
    }

    /** Crafts finished so far. */
    public long doneCrafts() {
        long left = 0;
        for (Step<K, D> s : steps) {
            left += s.remaining;
        }
        return totalCrafts - left;
    }

    public boolean cancelled() {
        return cancelled;
    }

    /** Every craft is finished and no batch runs. */
    public boolean finished() {
        return claims.isEmpty() && steps.stream().allMatch(s -> s.remaining == 0);
    }

    public int claimCount() {
        return claims.size();
    }

    /** Free items of the job (not held by a batch). */
    public Map<K, Long> buffer() {
        return Collections.unmodifiableMap(buffer);
    }

    /**
     * How many items the job holds, buffer and batches together: the sum of {@link #contents()},
     * kept as a count (the main thread checks job sizes every tick).
     */
    public long heldCount() {
        return held;
    }

    /**
     * Changes whenever the job changes (batches, finishes, releases, cancel, buffer). The main thread
     * skips its per-tick work for jobs that did not change (DESIGN.md §16.6). Not saved.
     */
    public long version() {
        return version;
    }

    /** Everything the job holds: its buffer and what its batches hold (what a save keeps). */
    public Map<K, Long> contents() {
        Map<K, Long> all = new LinkedHashMap<>(buffer);
        for (Claim<K> c : claims.values()) {
            c.held.forEach((k, v) -> add(all, k, v));
        }
        return all;
    }

    /**
     * How many crafts of {@code step} can start now with {@code perCraft} inputs each (the machine's
     * actual needs), at most {@code max}.
     */
    public long possible(int step, Map<K, Long> perCraft, long max) {
        if (cancelled) {
            return 0;
        }
        long n = Math.min(max, steps.get(step).waiting());
        for (Map.Entry<K, Long> e : perCraft.entrySet()) {
            if (e.getValue() <= 0) {
                continue;
            }
            n = Math.min(n, buffer.getOrDefault(e.getKey(), 0L) / e.getValue());
        }
        return Math.max(0, n);
    }

    /**
     * Starts a batch of {@code ops} crafts of {@code step}: moves their inputs from the buffer into
     * a claim. Returns the claim id, or 0 if the buffer does not hold enough (nothing changes then).
     */
    public long claim(int step, Map<K, Long> perCraft, long ops) {
        if (ops <= 0 || possible(step, perCraft, ops) < ops) {
            return 0;
        }
        Map<K, Long> per = new LinkedHashMap<>();
        Map<K, Long> held = new LinkedHashMap<>();
        perCraft.forEach((k, v) -> {
            if (v > 0) {
                per.put(k, v);
                long n = Math.multiplyExact(v, ops);
                remove(buffer, k, n);
                held.put(k, n);
            }
        });
        steps.get(step).inFlight += ops;
        version++;
        long claimId = nextClaim++;
        claims.put(claimId, new Claim<>(step, per, held, ops));
        return claimId;
    }

    /** Crafts a batch may still finish (0 if the claim is gone). */
    public long opsLeft(long claimId) {
        Claim<K> c = claims.get(claimId);
        return c == null ? 0 : c.opsLeft;
    }

    /**
     * {@code ops} crafts of the batch finished and gave {@code outputsPerCraft} each: their inputs are
     * used up and the outputs join the buffer. Returns the crafts accounted (fewer if the claim had
     * fewer left or is gone).
     */
    public long finish(long claimId, long ops, Map<K, Long> outputsPerCraft) {
        Claim<K> c = claims.get(claimId);
        if (c == null || ops <= 0) {
            return 0;
        }
        long n = Math.min(ops, c.opsLeft);
        version++;
        for (Map.Entry<K, Long> e : c.perCraft.entrySet()) {
            long used = Math.multiplyExact(e.getValue(), n);
            remove(c.held, e.getKey(), used);
            held -= used;
        }
        for (Map.Entry<K, Long> e : outputsPerCraft.entrySet()) {
            if (e.getValue() > 0) {
                long made = Math.multiplyExact(e.getValue(), n);
                add(buffer, e.getKey(), made);
                held = Math.addExact(held, made);
            }
        }
        Step<K, D> s = steps.get(c.step);
        s.remaining -= n;
        s.inFlight -= n;
        c.opsLeft -= n;
        if (c.opsLeft == 0) {
            claims.remove(claimId);
        }
        return n;
    }

    /** The batch stopped (machine gone, job cancelled): what it still holds goes back to the buffer. */
    public void release(long claimId) {
        Claim<K> c = claims.remove(claimId);
        if (c == null) {
            return;
        }
        c.held.forEach((k, v) -> add(buffer, k, v));
        steps.get(c.step).inFlight -= c.opsLeft;
        version++;
    }

    /** Ids of the running batches. */
    public List<Long> claimIds() {
        return List.copyOf(claims.keySet());
    }

    /** No more crafts start; running batches are released. Everything ends up in the buffer. */
    public void cancel() {
        cancelled = true;
        version++;
        for (long claimId : claimIds()) {
            release(claimId);
        }
    }

    /** Takes everything out of the buffer (to return it to storage). Batches must be released first. */
    public Map<K, Long> takeBuffer() {
        Map<K, Long> out = new LinkedHashMap<>(buffer);
        for (long v : buffer.values()) {
            held -= v;
        }
        buffer.clear();
        version++;
        return out;
    }

    /** Puts back what storage did not take. */
    public void putBack(K key, long amount) {
        if (amount > 0) {
            add(buffer, key, amount);
            held = Math.addExact(held, amount);
            version++;
        }
    }

    private static <K> void add(Map<K, Long> map, K key, long amount) {
        if (amount > 0) {
            map.merge(key, amount, Math::addExact);
        }
    }

    private static <K> void remove(Map<K, Long> map, K key, long amount) {
        long have = map.getOrDefault(key, 0L);
        if (have < amount) {
            throw new IllegalStateException("job holds " + have + " of " + key + ", not " + amount);
        }
        if (have == amount) {
            map.remove(key);
        } else {
            map.put(key, have - amount);
        }
    }
}
