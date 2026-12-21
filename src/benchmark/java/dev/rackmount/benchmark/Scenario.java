package dev.rackmount.benchmark;

import net.minecraft.gametest.framework.GameTestHelper;

/**
 * One setup the benchmark times (DESIGN.md §16.3): 32 machines enriching iron ore into iron dust
 * (1 ore → 2 dust, 200 ticks per operation), fed from and emptied into network storage.
 * Everything is called on the main thread, outside the timed part of the tick.
 */
public interface Scenario {

    /** Shown in the results. */
    String name();

    /** Places every block. */
    void build(GameTestHelper h);

    /**
     * Called every tick after {@link #build} until it returns {@code null} (the setup is ready and
     * its storage holds the ore); otherwise what it is still waiting for.
     */
    String waiting(GameTestHelper h);

    /** Iron dust made so far. */
    long produced(GameTestHelper h);

    /** Extra numbers for the results (e.g. network-thread time), sampled during the timed window. */
    default void sample(GameTestHelper h) {
    }

    default String extra() {
        return "";
    }

    /** Takes the setup apart before the next one is built (blocks are cleared afterwards anyway). */
    default void clear(GameTestHelper h) {
    }
}
