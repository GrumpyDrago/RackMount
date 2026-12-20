package dev.rackmount.core.network;

import static dev.rackmount.core.network.Grid.p;
import static org.junit.jupiter.api.Assertions.assertEquals;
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
}
