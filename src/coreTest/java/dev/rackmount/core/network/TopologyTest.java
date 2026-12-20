package dev.rackmount.core.network;

import static dev.rackmount.core.network.Grid.p;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class TopologyTest {

    @Test
    void controllerAndCablesFormAnOnlineNetwork() {
        Grid g = new Grid().put(p(0), NodeKind.CONTROLLER).cables(1, 5, NodeColor.NONE);
        Topology<Grid.Pos> t = Topology.discover(p(3), g, 100);
        assertEquals(Topology.Status.ONLINE, t.status());
        assertEquals(6, t.size());
        assertEquals(1, t.count(NodeKind.CONTROLLER));
        assertEquals(5, t.count(NodeKind.CABLE));
        assertEquals(p(0), t.controllers().get(0));
    }

    @Test
    void noControllerIsInert() {
        Grid g = new Grid().cables(0, 3, NodeColor.NONE);
        assertEquals(Topology.Status.NO_CONTROLLER, Topology.discover(p(0), g, 100).status());
    }

    @Test
    void twoControllersConflict() {
        Grid g = new Grid().put(p(0), NodeKind.CONTROLLER).cables(1, 3, NodeColor.NONE).put(p(4), NodeKind.CONTROLLER);
        Topology<Grid.Pos> t = Topology.discover(p(2), g, 100);
        assertEquals(Topology.Status.CONFLICT, t.status());
        assertEquals(2, t.controllers().size());
    }

    @Test
    void startingOnANonNetworkBlockGivesNull() {
        assertNull(Topology.discover(p(0), new Grid(), 100));
    }

    @Test
    void differentColorsDoNotConnect() {
        Grid g = new Grid().put(p(0), NodeKind.CONTROLLER)
                .put(p(1), NodeKind.CABLE, NodeColor.RED)
                .put(p(2), NodeKind.CABLE, NodeColor.BLUE)
                .put(p(3), NodeKind.CONTROLLER);
        Topology<Grid.Pos> left = Topology.discover(p(0), g, 100);
        Topology<Grid.Pos> right = Topology.discover(p(3), g, 100);
        assertEquals(Topology.Status.ONLINE, left.status());
        assertEquals(Topology.Status.ONLINE, right.status());
        assertTrue(left.contains(p(1)));
        assertFalse(left.contains(p(2)));
        assertTrue(right.contains(p(2)));
    }

    @Test
    void uncoloredConnectsToAnyColorAndSameColorsConnect() {
        Grid g = new Grid().put(p(0), NodeKind.CONTROLLER)
                .put(p(1), NodeKind.CABLE, NodeColor.RED)
                .put(p(2), NodeKind.CABLE, NodeColor.RED)
                .put(p(3), NodeKind.CABLE, NodeColor.NONE)
                .put(p(4), NodeKind.CABLE, NodeColor.GREEN);
        assertEquals(5, Topology.discover(p(0), g, 100).size());
    }

    @Test
    void colorRule() {
        assertTrue(NodeColor.RED.connectsTo(NodeColor.RED));
        assertTrue(NodeColor.NONE.connectsTo(NodeColor.RED));
        assertTrue(NodeColor.RED.connectsTo(NodeColor.NONE));
        assertFalse(NodeColor.RED.connectsTo(NodeColor.BLUE));
    }

    @Test
    void fillStopsAtTheLimitAndReportsTooLarge() {
        Grid g = new Grid().put(p(0), NodeKind.CONTROLLER).cables(1, 50, NodeColor.NONE);
        Topology<Grid.Pos> t = Topology.discover(p(0), g, 10);
        assertEquals(Topology.Status.TOO_LARGE, t.status());
        assertEquals(10, t.size());
    }

    @Test
    void exactlyAtTheLimitIsFine() {
        Grid g = new Grid().put(p(0), NodeKind.CONTROLLER).cables(1, 9, NodeColor.NONE);
        assertEquals(Topology.Status.ONLINE, Topology.discover(p(0), g, 10).status());
    }

    @Test
    void fillsInThreeDimensions() {
        Grid g = new Grid().put(p(0, 0, 0), NodeKind.CONTROLLER)
                .put(p(0, 1, 0), NodeKind.CABLE).put(p(0, 1, 1), NodeKind.CABLE).put(p(1, 1, 1), NodeKind.SWITCH_RACK);
        Topology<Grid.Pos> t = Topology.discover(p(1, 1, 1), g, 100);
        assertEquals(4, t.size());
        assertEquals(1, t.count(NodeKind.SWITCH_RACK));
    }

    @Test
    void invalidLimitIsRejected() {
        Grid g = new Grid().put(p(0), NodeKind.CONTROLLER);
        assertThrows(IllegalArgumentException.class, () -> Topology.discover(p(0), g, 0));
    }
}
