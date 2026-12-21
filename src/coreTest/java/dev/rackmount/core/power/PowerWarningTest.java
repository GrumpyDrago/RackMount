package dev.rackmount.core.power;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.rackmount.core.power.PowerAllocator.Consumer;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The power warning (DESIGN.md §6.5) and the demand and rates it is judged from. */
class PowerWarningTest {

    private static final List<Consumer<String>> RACKS = List.of(
            new Consumer<>("a", 100, 5, false, 0),
            new Consumer<>("b", 100, 5, false, 1));

    private static NetworkPower<String> network(long capacity, int averageTicks) {
        return new NetworkPower<>(new NetworkPower.Config<>(capacity, 20, RACKS, 0, averageTicks));
    }

    private static PowerWarning.Kind kind(NetworkPower<String> p) {
        return PowerWarning.of(p.gauge()).kind();
    }

    @Test
    void demandCountsRacksThatCouldNotBePaid() {
        NetworkPower<String> p = network(1_000, 1);
        p.receive(120); // infrastructure and one rack
        p.tick(1);
        assertEquals(120, p.gauge().draw());
        assertEquals(220, p.gauge().demand());
        assertEquals(PowerWarning.Kind.SHORTAGE, kind(p));
        PowerWarning w = PowerWarning.of(p.gauge());
        assertEquals(120, w.input());
        assertEquals(220, w.demand());
    }

    @Test
    void noEnergyAtAllIsAShortage() {
        NetworkPower<String> p = network(1_000, 1);
        p.tick(1);
        assertEquals(PowerWarning.Kind.SHORTAGE, kind(p));
    }

    @Test
    void ratesAreMovingAverages() {
        NetworkPower<String> p = network(1_000_000, 4);
        p.receive(1_000);
        p.tick(1); // the first tick sets the average
        assertEquals(1_000, p.gauge().inputRate());
        assertEquals(220, p.gauge().demandRate());
        p.tick(2); // nothing came in: a quarter of the way to 0
        assertEquals(750, p.gauge().inputRate());
        p.receive(400);
        p.collectInbox();
        p.tick(3); // energy received between ticks counts for the next tick
        assertEquals(663, p.gauge().inputRate()); // 750 + (400 - 750) / 4 = 662.5
    }

    @Test
    void aFullPoolFedExactlyItsDrawIsFine() {
        NetworkPower<String> p = network(10_000, 20);
        p.receive(10_000);
        for (int t = 1; t <= 200; t++) {
            p.tick(t);
            p.receive(220); // what the Controller accepts: the space the tick freed
        }
        assertEquals(PowerWarning.Kind.NONE, kind(p));
    }

    /** After a rack starts drawing more, the input average lags the draw's: still no warning. */
    @Test
    void aFullPoolAfterTheDrawGoesUpIsFine() {
        // Full from a save (not received), so the input average starts at what comes in.
        NetworkPower<String> p = new NetworkPower<>(100_000, new NetworkPower.Config<>(100_000, 20, RACKS, 0, 100),
                new PowerLink<>());
        for (int t = 1; t <= 400; t++) {
            if (t == 200) {
                p.setDraws(java.util.Map.of("a", 5_000L));
            }
            p.tick(t);
            p.receive(p.gauge().draw()); // the space the tick freed
            assertEquals(PowerWarning.Kind.NONE, kind(p), "tick " + t);
        }
    }

    @Test
    void lessInThanOutDrainsAndSaysWhenItIsEmpty() {
        NetworkPower<String> p = network(1_000_000, 1);
        p.receive(1_000_000);
        p.tick(1);
        for (int t = 2; t <= 300; t++) {
            p.receive(120); // 100 FE/t short
            p.tick(t);
        }
        PowerWarning w = PowerWarning.of(p.gauge());
        assertEquals(PowerWarning.Kind.DRAINING, w.kind());
        assertEquals(120, w.input());
        assertEquals(220, w.demand());
        assertEquals(p.gauge().stored() / 100, w.ticksLeft());
    }

    @Test
    void chargingIsFine() {
        NetworkPower<String> p = network(1_000_000, 1);
        for (int t = 1; t <= 50; t++) {
            p.receive(1_000);
            p.tick(t);
        }
        assertEquals(PowerWarning.Kind.NONE, kind(p));
    }

    @Test
    void wantingMoreThanThePoolHoldsIsOverCapacity() {
        NetworkPower<String> p = network(200, 1); // demand 220
        p.receive(200);
        p.tick(1);
        assertEquals(PowerWarning.Kind.OVER_CAPACITY, kind(p));
    }

    @Test
    void nothingWantedNothingToWarnAbout() {
        NetworkPower<String> p = new NetworkPower<>(new NetworkPower.Config<String>(1_000, 0, List.of(), 0));
        p.tick(1);
        assertEquals(PowerWarning.Kind.NONE, kind(p));
    }
}
