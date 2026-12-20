package dev.rackmount.core.processing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class MachineGroupTest {

    private static MachineGroup<String, String> chain() {
        return MachineGroup.of(1, "ore", 0, MachineGroup.Mode.CHAIN);
    }

    @Test
    void parallelMembersMustShareAType() {
        MachineGroup<String, String> g = MachineGroup.<String, String>of(1, "smelt", 0, MachineGroup.Mode.PARALLEL)
                .withMember("a").withMember("b");
        Map<String, String> types = Map.of("a", "furnace", "b", "furnace", "c", "smoker");
        assertTrue(g.problems(types::get, 16).isEmpty());
        assertEquals(Set.of(MachineGroup.Problem.MIXED_TYPES), g.withMember("c").problems(types::get, 16));
    }

    @Test
    void sizeIsLimited() {
        MachineGroup<String, String> g = chain();
        for (int i = 0; i < 4; i++) {
            g = g.withMember("m" + i);
        }
        assertTrue(g.problems(r -> "t", 4).isEmpty());
        assertEquals(Set.of(MachineGroup.Problem.TOO_LARGE), g.withMember("m4").problems(r -> "t", 4));
    }

    @Test
    void chainsMayBranchButNotLoop() {
        MachineGroup<String, String> g = chain().withEdge("crusher", "enricher1", Optional.empty())
                .withEdge("crusher", "enricher2", Optional.of("dust"))
                .withEdge("enricher1", "smelter", Optional.empty())
                .withEdge("enricher2", "smelter", Optional.empty());
        assertFalse(g.hasCycle());
        assertTrue(g.problems(r -> null, 16).isEmpty());
        MachineGroup<String, String> loop = g.withEdge("smelter", "crusher", Optional.empty());
        assertTrue(loop.hasCycle());
        assertEquals(Set.of(MachineGroup.Problem.CYCLE), loop.problems(r -> null, 16));
        assertTrue(chain().withEdge("a", "a", Optional.empty()).problems(r -> null, 16)
                .contains(MachineGroup.Problem.SELF_EDGE));
    }

    @Test
    void longChainsDoNotOverflowTheCycleCheck() {
        MachineGroup<String, String> g = chain();
        for (int i = 0; i < 20_000; i++) {
            g = new MachineGroup<>(1, "x", 0, MachineGroup.Mode.CHAIN, List.of(),
                    append(g.edges(), new MachineGroup.Edge<>("n" + i, "n" + (i + 1), Optional.empty())));
        }
        assertFalse(g.hasCycle());
    }

    private static <T> List<T> append(List<T> list, T item) {
        List<T> out = new ArrayList<>(list);
        out.add(item);
        return out;
    }

    @Test
    void edgesAreReplacedAndRemovedWithTheirMembers() {
        MachineGroup<String, String> g = chain().withEdge("a", "b", Optional.empty()).withEdge("a", "b", Optional.of("x"));
        assertEquals(1, g.edges().size());
        assertEquals(Optional.of("x"), g.edges().get(0).filter());
        assertEquals(List.of("a", "b"), g.members());
        MachineGroup<String, String> without = g.withEdge("b", "c", Optional.empty()).withoutMember("b");
        assertEquals(List.of("a", "c"), without.members());
        assertTrue(without.edges().isEmpty());
    }

    @Test
    void filteredEdgesAcceptOnlyTheirItem() {
        MachineGroup.Edge<String, String> any = new MachineGroup.Edge<>("a", "b", Optional.empty());
        MachineGroup.Edge<String, String> dust = new MachineGroup.Edge<>("a", "c", Optional.of("dust"));
        assertTrue(any.accepts("ingot"));
        assertTrue(dust.accepts("dust"));
        assertFalse(dust.accepts("ingot"));
    }

    @Test
    void roundRobinTakesTurnsAndSkipsTargetsThatRefuse() {
        RoundRobin<String> rr = new RoundRobin<>();
        List<String> targets = List.of("x", "y", "z");
        List<String> picks = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            picks.add(rr.pick("src", targets, t -> true).orElseThrow());
        }
        assertEquals(List.of("x", "y", "z", "x", "y", "z"), picks);
        assertEquals(Optional.of("z"), rr.pick("src", targets, t -> t.equals("z"))); // x and y full
        assertEquals(Optional.of("x"), rr.pick("src", targets, t -> true));
        assertEquals(Optional.empty(), rr.pick("src", targets, t -> false));
        assertEquals(Optional.empty(), rr.pick("src", List.of(), t -> true));
    }
}
