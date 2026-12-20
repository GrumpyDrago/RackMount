package dev.rackmount.core.network;

import static dev.rackmount.core.network.Grid.p;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class NetworkIndexTest {

    final NetworkIndex<Grid.Pos> index = new NetworkIndex<>();

    Set<Grid.Pos> range(int from, int to) {
        Set<Grid.Pos> set = new HashSet<>();
        for (int x = from; x <= to; x++) {
            set.add(p(x));
        }
        return set;
    }

    @Test
    void placingManyConnectedBlocksAtOnceIsOneFloodFill() {
        Grid g = new Grid().put(p(0), NodeKind.CONTROLLER).cables(1, 20, NodeColor.NONE);
        NetworkIndex.Result<Grid.Pos> r = index.rebuild(range(0, 20), g, 1000);
        assertEquals(1, r.floodFills());
        assertEquals(1, r.added().size());
        assertEquals(21, r.added().get(0).topology().size());
        assertSame(index.networkAt(p(0)), index.networkAt(p(20)));
    }

    @Test
    void removingAMiddleBlockSplitsTheNetwork() {
        Grid g = new Grid().put(p(0), NodeKind.CONTROLLER).cables(1, 9, NodeColor.NONE);
        index.rebuild(range(0, 9), g, 1000);
        long oldId = index.networkAt(p(0)).id();

        g.remove(p(5));
        NetworkIndex.Result<Grid.Pos> r = index.rebuild(Set.of(p(5)), g, 1000);
        assertEquals(1, r.removed().size());
        assertEquals(2, r.added().size());
        assertNull(index.networkAt(p(5)));
        assertEquals(Topology.Status.ONLINE, index.networkAt(p(0)).topology().status());
        assertEquals(Topology.Status.NO_CONTROLLER, index.networkAt(p(9)).topology().status());
        assertNotEquals(oldId, index.networkAt(p(0)).id());
    }

    @Test
    void joiningTwoNetworksWithAControllerEachConflicts() {
        Grid g = new Grid().put(p(0), NodeKind.CONTROLLER).cables(1, 2, NodeColor.NONE)
                .cables(4, 5, NodeColor.NONE).put(p(6), NodeKind.CONTROLLER);
        index.rebuild(range(0, 6), g, 1000);
        assertEquals(2, index.networks().size());

        g.put(p(3), NodeKind.CABLE);
        NetworkIndex.Result<Grid.Pos> r = index.rebuild(Set.of(p(3)), g, 1000);
        assertEquals(2, r.removed().size());
        assertEquals(1, r.added().size());
        assertEquals(Topology.Status.CONFLICT, index.networkAt(p(3)).topology().status());

        g.remove(p(6));
        index.rebuild(Set.of(p(6)), g, 1000);
        assertEquals(Topology.Status.ONLINE, index.networkAt(p(3)).topology().status());
    }

    @Test
    void untouchedNetworksKeepTheirIdentity() {
        Grid g = new Grid().put(p(0), NodeKind.CONTROLLER).cables(1, 3, NodeColor.NONE)
                .put(p(0, 10, 0), NodeKind.CONTROLLER);
        index.rebuild(Set.of(p(0), p(1), p(2), p(3), p(0, 10, 0)), g, 1000);
        NetworkIndex.Network<Grid.Pos> far = index.networkAt(p(0, 10, 0));

        g.put(p(4), NodeKind.CABLE);
        index.rebuild(Set.of(p(4)), g, 1000);
        assertSame(far, index.networkAt(p(0, 10, 0)));
        assertEquals(5, index.networkAt(p(4)).topology().size());
    }

    @Test
    void recoloringACableSplitsAndRejoins() {
        Grid g = new Grid().put(p(0), NodeKind.CONTROLLER)
                .put(p(1), NodeKind.CABLE, NodeColor.RED)
                .put(p(2), NodeKind.CABLE, NodeColor.RED)
                .put(p(3), NodeKind.CONTROLLER);
        index.rebuild(range(0, 3), g, 1000);
        assertEquals(Topology.Status.CONFLICT, index.networkAt(p(0)).topology().status());

        g.put(p(2), NodeKind.CABLE, NodeColor.BLUE); // dyed
        index.rebuild(Set.of(p(2)), g, 1000);
        assertEquals(Topology.Status.ONLINE, index.networkAt(p(0)).topology().status());
        assertEquals(Topology.Status.ONLINE, index.networkAt(p(3)).topology().status());
    }

    @Test
    void theRestOfAnOversizedNetworkIsNotMistakenForASmallWorkingOne() {
        // 30 blocks with the controller at the far end; the limit is 10.
        Grid g = new Grid().cables(0, 28, NodeColor.NONE).put(p(29), NodeKind.CONTROLLER);
        index.rebuild(range(0, 29), g, 10);
        for (NetworkIndex.Network<Grid.Pos> n : index.networks()) {
            assertEquals(Topology.Status.TOO_LARGE, n.topology().status(), "fragment " + n.topology());
        }
        assertNotNull(index.networkAt(p(29)));
        assertEquals(Topology.Status.TOO_LARGE, index.networkAt(p(29)).topology().status());
    }

    @Test
    void shrinkingBelowTheLimitComesBackOnline() {
        Grid g = new Grid().put(p(0), NodeKind.CONTROLLER).cables(1, 14, NodeColor.NONE);
        index.rebuild(range(0, 14), g, 10);
        assertEquals(Topology.Status.TOO_LARGE, index.networkAt(p(0)).topology().status());
        for (int x = 9; x <= 14; x++) {
            g.remove(p(x));
        }
        index.rebuild(range(9, 14), g, 10);
        assertEquals(Topology.Status.ONLINE, index.networkAt(p(0)).topology().status());
        for (int x = 9; x <= 14; x++) {
            assertNull(index.networkAt(p(x)));
        }
    }

    @Test
    void removingTheOnlyBlockLeavesNothing() {
        Grid g = new Grid().put(p(0), NodeKind.CONTROLLER);
        index.rebuild(Set.of(p(0)), g, 10);
        g.remove(p(0));
        NetworkIndex.Result<Grid.Pos> r = index.rebuild(Set.of(p(0)), g, 10);
        assertEquals(1, r.removed().size());
        assertEquals(0, r.added().size());
        assertEquals(0, index.networks().size());
    }

    // ---- access (DESIGN.md §10, BUILD) -----------------------------------------------------------

    /** Leaves out whatever is in {@code denied}; the set can change between rebuilds. */
    final Set<Grid.Pos> denied = new HashSet<>();
    final NetworkIndex.Access<Grid.Pos> access = component -> {
        Set<Grid.Pos> out = new HashSet<>(denied);
        out.retainAll(component.nodes());
        return out;
    };

    @Test
    void excludedBlocksStayOutAndSplitTheRest() {
        Grid g = new Grid().put(p(0), NodeKind.CONTROLLER).cables(1, 9, NodeColor.NONE);
        denied.add(p(5));
        NetworkIndex.Result<Grid.Pos> r = index.rebuild(range(0, 9), g, 1000, access);
        assertNull(index.networkAt(p(5)));
        assertTrue(index.isExcluded(p(5)));
        assertEquals(Set.of(p(5)), r.excluded());
        assertEquals(5, index.networkAt(p(0)).topology().size());
        assertEquals(Topology.Status.ONLINE, index.networkAt(p(0)).topology().status());
        assertEquals(Topology.Status.NO_CONTROLLER, index.networkAt(p(9)).topology().status());
        assertEquals(2, index.networks().size());
    }

    @Test
    void anExcludedRackDoesNotJoinButTheNetworkStillWorks() {
        Grid g = new Grid().put(p(0), NodeKind.CONTROLLER).put(p(1), NodeKind.RACK).put(p(2), NodeKind.RACK);
        denied.add(p(2));
        index.rebuild(range(0, 2), g, 1000, access);
        assertEquals(2, index.networkAt(p(0)).topology().size());
        assertEquals(1, index.networkAt(p(0)).topology().count(NodeKind.RACK));
        assertNull(index.networkAt(p(2)));
    }

    /** Granting access later (e.g. a card added) only needs a rebuild of any part of the component. */
    @Test
    void changedAccessIsAppliedWhenAnyPartIsRebuilt() {
        Grid g = new Grid().put(p(0), NodeKind.CONTROLLER).cables(1, 9, NodeColor.NONE);
        denied.add(p(5));
        index.rebuild(range(0, 9), g, 1000, access);
        long farId = index.networkAt(p(9)).id();

        denied.clear();
        NetworkIndex.Result<Grid.Pos> r = index.rebuild(Set.of(p(0)), g, 1000, access);
        assertFalse(index.isExcluded(p(5)));
        assertSame(index.networkAt(p(0)), index.networkAt(p(9)));
        assertEquals(10, index.networkAt(p(0)).topology().size());
        assertTrue(r.removed().stream().anyMatch(n -> n.id() == farId), "the split-off part is rebuilt too");
        assertEquals(1, index.networks().size());

        // And taken away again: rebuilding from the far end judges the whole component.
        denied.add(p(5));
        index.rebuild(Set.of(p(9)), g, 1000, access);
        assertNull(index.networkAt(p(5)));
        assertEquals(2, index.networks().size());
        assertEquals(5, index.networkAt(p(0)).topology().size());
    }

    @Test
    void removingAnExcludedBlockForgetsIt() {
        Grid g = new Grid().put(p(0), NodeKind.CONTROLLER).cables(1, 3, NodeColor.NONE);
        denied.add(p(3));
        index.rebuild(range(0, 3), g, 1000, access);
        assertTrue(index.isExcluded(p(3)));
        g.remove(p(3));
        index.rebuild(Set.of(p(3)), g, 1000, access);
        assertFalse(index.isExcluded(p(3)));
        assertEquals(3, index.networkAt(p(0)).topology().size());
    }

    /** No node ever belongs to two networks, whatever the exclusions do. */
    @Test
    void everyNodeBelongsToOneNetwork() {
        Grid g = new Grid().put(p(0), NodeKind.CONTROLLER).cables(1, 30, NodeColor.NONE);
        java.util.Random random = new java.util.Random(8);
        index.rebuild(range(0, 30), g, 1000, access);
        for (int round = 0; round < 200; round++) {
            denied.clear();
            for (int i = 0; i < 3; i++) {
                denied.add(p(random.nextInt(31)));
            }
            index.rebuild(Set.of(p(random.nextInt(31))), g, 1000, access);
            java.util.Map<Grid.Pos, Long> owner = new java.util.HashMap<>();
            for (NetworkIndex.Network<Grid.Pos> n : index.networks()) {
                for (Grid.Pos pos : n.topology().nodes()) {
                    assertNull(owner.put(pos, n.id()), "node in two networks: " + pos);
                    assertSame(n, index.networkAt(pos));
                    assertFalse(denied.contains(pos), "denied node joined: " + pos);
                }
            }
            for (int x = 0; x <= 30; x++) {
                assertEquals(!owner.containsKey(p(x)), index.isExcluded(p(x)), "x=" + x);
            }
        }
    }
}
