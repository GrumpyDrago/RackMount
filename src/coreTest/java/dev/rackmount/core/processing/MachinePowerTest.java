package dev.rackmount.core.processing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.rackmount.core.network.NetworkState;
import dev.rackmount.core.power.NetworkPower;
import dev.rackmount.core.power.PowerAllocator;
import dev.rackmount.core.power.PowerLink;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Machines inside a network: draws reach the power pool, finished ops reach the link. */
class MachinePowerTest {

    @SafeVarargs
    private static NetworkState<String, String, String, String> network(long energy, MachineLink<String> link,
                                                                 PowerAllocator.Consumer<String>... racks) {
        NetworkPower.Config<String> config = new NetworkPower.Config<>(1_000_000, 0, List.of(racks), 0);
        NetworkPower<String> power = new NetworkPower<>(energy, config, new PowerLink<>());
        return new NetworkState<>(1, null, power, link);
    }

    private static PowerAllocator.Consumer<String> rack(String id, long draw, int priority) {
        return new PowerAllocator.Consumer<>(id, draw, priority, false, 0);
    }

    @Test
    void runningMachinesDrawIdlePlusActive() {
        MachineLink<String> link = new MachineLink<>();
        NetworkState<String, String, String, String> n = network(10_000, link, rack("m", 8, 5));
        n.machines().add("m", 8, false);
        n.tick(1);
        assertEquals(8, n.power().gauge().draw());
        n.machines().setWork("m", new Machines.Work(1, 1, 10, 100, 8, 20));
        n.tick(2);
        assertEquals(28, n.power().gauge().draw());
    }

    @Test
    void anActiveMachineCanPushALessImportantRackOff() {
        MachineLink<String> link = new MachineLink<>();
        // 40 FE: the machine idles at 8 next to a 30 FE rack; running it needs 28.
        NetworkState<String, String, String, String> n = network(40, link, rack("m", 8, 9), rack("lamp", 30, 1));
        n.machines().add("m", 8, false);
        n.tick(1);
        assertTrue(n.power().isPowered("lamp"));
        n.power().receive(40);
        n.machines().setWork("m", new Machines.Work(1, 1, 10, 100, 8, 20));
        n.tick(2);
        assertTrue(n.power().isPowered("m"));
        assertFalse(n.power().isPowered("lamp"));
    }

    @Test
    void completionsAndViewsReachTheLink() {
        MachineLink<String> link = new MachineLink<>();
        NetworkState<String, String, String, String> n = network(1_000_000, link, rack("m", 8, 5));
        n.setMachineViewInterval(1);
        n.machines().add("m", 8, false);
        n.machines().setWork("m", new Machines.Work(3, 9, 5, 100, 8, 20));
        for (int t = 1; t <= 20; t++) {
            n.tick(t);
        }
        List<Machines.Completion<String>> done = new ArrayList<>();
        link.drain(done::add);
        assertEquals(4, done.stream().mapToInt(Machines.Completion::ops).sum());
        assertEquals(3, done.get(0).version());
        Map<String, Machines.View> views = link.views();
        assertEquals(Machines.Status.RUNNING, views.get("m").status());
    }

    @Test
    void anUnpoweredNetworkRunsNoMachine() {
        MachineLink<String> link = new MachineLink<>();
        NetworkState<String, String, String, String> n = network(0, link, rack("m", 8, 5));
        n.machines().add("m", 8, false);
        n.machines().setWork("m", new Machines.Work(1, 1, 1, 100, 8, 20));
        for (int t = 1; t <= 10; t++) {
            n.tick(t);
        }
        List<Machines.Completion<String>> done = new ArrayList<>();
        link.drain(done::add);
        assertTrue(done.isEmpty());
    }

    @Test
    void drawOverridesStopWhenTheLastMachineLeaves() {
        MachineLink<String> link = new MachineLink<>();
        NetworkState<String, String, String, String> n = network(10_000, link, rack("m", 8, 5));
        n.machines().add("m", 8, false);
        n.machines().setWork("m", new Machines.Work(1, 1, 10, 100, 8, 20));
        n.tick(1);
        assertEquals(28, n.power().gauge().draw());
        n.machines().remove("m");
        n.tick(2);
        assertEquals(8, n.power().gauge().draw()); // back to the configured draw
    }
}
