package dev.rackmount.core.crafting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class PlannerTest {

    private static final String BENCH = "assembler";
    private static final String FURNACE = "furnace";
    private static final Planner.Limits LIMITS = Planner.Limits.of(32, 10_000);

    private static long order;

    private static Pattern<String, String> p(String target, Map<String, Long> in, Map<String, Long> out) {
        return p(target, 0, in, out);
    }

    private static Pattern<String, String> p(String target, int priority, Map<String, Long> in, Map<String, Long> out) {
        return new Pattern<>(in, out, target, priority, order++, target + in + out);
    }

    // log -> 4 planks; 2 planks -> 4 sticks; raw iron -> ingot (furnace); piston recipe.
    private static final Pattern<String, String> PLANKS = p(BENCH, Map.of("log", 1L), Map.of("planks", 4L));
    private static final Pattern<String, String> STICKS = p(BENCH, Map.of("planks", 2L), Map.of("stick", 4L));
    private static final Pattern<String, String> INGOT = p(FURNACE, Map.of("raw_iron", 1L), Map.of("iron", 1L));
    private static final Pattern<String, String> PISTON = p(BENCH,
            Map.of("planks", 3L, "cobble", 4L, "iron", 1L, "redstone", 1L), Map.of("piston", 1L));

    private static PatternBook<String, String> book(List<Pattern<String, String>> patterns) {
        return new PatternBook<>(patterns);
    }

    private static CraftPlan<String, String> plan(String target, long amount, Map<String, Long> stock,
                                                  List<Pattern<String, String>> patterns) {
        return Planner.plan(target, amount, stock, book(patterns), Set.of(BENCH, FURNACE), LIMITS);
    }

    @Test
    void multiStepPlan() {
        CraftPlan<String, String> plan = plan("piston", 2,
                Map.of("log", 10L, "cobble", 64L, "raw_iron", 5L, "redstone", 5L), List.of(PLANKS, INGOT, PISTON));
        assertEquals(CraftPlan.Status.OK, plan.status());
        // 2 pistons need 6 planks = 2 crafts of planks (8 made), 2 ingots, 8 cobble, 2 redstone.
        assertEquals(Map.of("log", 2L, "cobble", 8L, "raw_iron", 2L, "redstone", 2L), plan.fromStorage());
        assertEquals(Map.of("planks", 8L, "iron", 2L, "piston", 2L), plan.produced());
        Map<Pattern<String, String>, Long> crafts = new java.util.HashMap<>();
        plan.steps().forEach(s -> crafts.put(s.pattern(), s.crafts()));
        assertEquals(Map.of(PLANKS, 2L, INGOT, 2L, PISTON, 2L), crafts);
        // Inputs are planned before what uses them.
        assertEquals(PISTON, plan.steps().get(plan.steps().size() - 1).pattern());
        assertEquals(14 + 12, plan.jobSize());
    }

    @Test
    void storageIsUsedBeforeCraftingButNotForTheRequestedItem() {
        CraftPlan<String, String> plan = plan("planks", 4, Map.of("planks", 100L, "log", 5L), List.of(PLANKS));
        assertEquals(CraftPlan.Status.OK, plan.status());
        assertEquals(Map.of("log", 1L), plan.fromStorage());
        CraftPlan<String, String> sticks = plan("stick", 4, Map.of("planks", 100L), List.of(PLANKS, STICKS));
        assertEquals(Map.of("planks", 2L), sticks.fromStorage());
        assertEquals(1, sticks.steps().size());
    }

    @Test
    void surplusFromOneCraftFeedsTheNext() {
        // 2 sticks need 2 planks (1 log -> 4); 2 more planks for a second need come from the surplus.
        Pattern<String, String> both = p(BENCH, Map.of("stick", 1L, "planks", 2L), Map.of("thing", 1L));
        CraftPlan<String, String> plan = plan("thing", 1, Map.of("log", 9L), List.of(PLANKS, STICKS, both));
        assertEquals(CraftPlan.Status.OK, plan.status());
        assertEquals(Map.of("log", 1L), plan.fromStorage(), "4 planks cover the sticks and the thing");
    }

    @Test
    void byproductsCount() {
        Pattern<String, String> milk = p(BENCH, Map.of("milk_bucket", 1L, "wheat", 3L), Map.of("cake", 1L, "bucket", 1L));
        Pattern<String, String> pail = p(BENCH, Map.of("bucket", 1L, "x", 1L), Map.of("pail", 1L));
        Pattern<String, String> combo = p(BENCH, Map.of("cake", 1L, "pail", 1L), Map.of("feast", 1L));
        CraftPlan<String, String> plan = plan("feast", 1, Map.of("milk_bucket", 1L, "wheat", 3L, "x", 1L),
                List.of(milk, pail, combo));
        assertEquals(CraftPlan.Status.OK, plan.status());
        assertFalse(plan.fromStorage().containsKey("bucket"), "the cake's bucket is reused");
    }

    @Test
    void missingItemsAndMachinesAreListed() {
        CraftPlan<String, String> plan = plan("piston", 1, Map.of("log", 1L, "cobble", 2L), List.of(PLANKS, INGOT, PISTON));
        assertEquals(CraftPlan.Status.MISSING, plan.status());
        assertEquals(Map.of("cobble", 2L, "raw_iron", 1L, "redstone", 1L), plan.missing());
        assertFalse(plan.startable());

        CraftPlan<String, String> noFurnace = Planner.plan("iron", 1, Map.of("raw_iron", 1L),
                book(List.of(INGOT)), Set.of(BENCH), LIMITS);
        assertEquals(CraftPlan.Status.MISSING, noFurnace.status());
        assertEquals(Set.of(FURNACE), noFurnace.missingTargets());
        assertTrue(noFurnace.missing().isEmpty());
    }

    @Test
    void noPattern() {
        assertEquals(CraftPlan.Status.NO_PATTERN, plan("diamond", 1, Map.of(), List.of(PLANKS)).status());
    }

    @Test
    void priorityAndAvailableTargetsChooseThePattern() {
        Pattern<String, String> low = p(BENCH, 1, Map.of("a", 1L), Map.of("out", 1L));
        Pattern<String, String> high = p(BENCH, 5, Map.of("b", 1L), Map.of("out", 1L));
        Pattern<String, String> best = p("absent", 9, Map.of("c", 1L), Map.of("out", 1L));
        CraftPlan<String, String> plan = plan("out", 1, Map.of("a", 5L, "b", 5L), List.of(low, high, best));
        assertEquals(CraftPlan.Status.OK, plan.status());
        assertEquals(Map.of("b", 1L), plan.fromStorage(), "highest priority among patterns the network can run");
    }

    @Test
    void cyclesAreDetected() {
        Pattern<String, String> blockFromIngots = p(BENCH, Map.of("ingot", 9L), Map.of("block", 1L));
        Pattern<String, String> ingotsFromBlock = p(BENCH, Map.of("block", 1L), Map.of("ingot", 9L));
        CraftPlan<String, String> plan = plan("block", 1, Map.of(), List.of(blockFromIngots, ingotsFromBlock));
        assertEquals(CraftPlan.Status.CYCLE, plan.status());
        assertFalse(plan.startable());
        // With blocks in storage the same patterns plan fine.
        CraftPlan<String, String> fine = plan("ingot", 9, Map.of("block", 1L), List.of(blockFromIngots, ingotsFromBlock));
        assertEquals(CraftPlan.Status.OK, fine.status());
        // A pattern that needs its own output.
        Pattern<String, String> self = p(BENCH, Map.of("seed", 1L), Map.of("seed", 2L));
        assertEquals(CraftPlan.Status.CYCLE, plan("seed", 1, Map.of(), List.of(self)).status());
        assertEquals(CraftPlan.Status.OK, plan("seed", 1, Map.of("seed", 1L), List.of(self)).status());
    }

    @Test
    void depthLimit() {
        List<Pattern<String, String>> chain = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            chain.add(p(BENCH, Map.of("i" + i, 1L), Map.of("i" + (i + 1), 1L)));
        }
        Map<String, Long> stock = Map.of("i0", 1L);
        assertEquals(CraftPlan.Status.TOO_DEEP, Planner.plan("i40", 1, stock, book(chain), Set.of(BENCH),
                Planner.Limits.of(32, 10_000)).status());
        assertEquals(CraftPlan.Status.OK, Planner.plan("i40", 1, stock, book(chain), Set.of(BENCH),
                Planner.Limits.of(64, 10_000)).status());
    }

    @Test
    void timeBudget() {
        List<Pattern<String, String>> wide = new ArrayList<>();
        // i(k+1) needs i(k) and a(k), and a(k) needs i(k) again: the calls double per level.
        for (int i = 0; i < 30; i++) {
            wide.add(p(BENCH, Map.of("i" + i, 1L, "a" + i, 1L), Map.of("i" + (i + 1), 1L)));
            wide.add(p(BENCH, Map.of("i" + i, 1L), Map.of("a" + i, 1L)));
        }
        AtomicLong now = new AtomicLong();
        Planner.Limits slow = new Planner.Limits(64, 1_000, () -> now.addAndGet(100)); // each read: +100 ns
        assertEquals(CraftPlan.Status.TOO_COMPLEX, Planner.plan("i30", 1, Map.of(), book(wide), Set.of(BENCH), slow).status());
    }

    @Test
    void hugeAmountsDoNotOverflow() {
        Pattern<String, String> big = p(BENCH, Map.of("a", Long.MAX_VALUE / 2), Map.of("b", 1L));
        assertEquals(CraftPlan.Status.TOO_COMPLEX, plan("b", 4, Map.of(), List.of(big)).status());
    }
}
