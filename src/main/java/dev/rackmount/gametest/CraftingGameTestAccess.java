package dev.rackmount.gametest;

import dev.rackmount.storage.ItemKey;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.Item;

/**
 * The crafting test setup of {@link CraftingGameTests} for compat tests in other packages: a
 * network with storage, a Compute Rack, a planks pattern, an assembler and a furnace Machine Rack.
 */
public final class CraftingGameTestAccess {

    public static final BlockPos TERMINAL = CraftingGameTests.TERMINAL;
    public static final BlockPos FURNACE = CraftingGameTests.FURNACE;
    public static final BlockPos STORAGE = CraftingGameTests.STORAGE;

    private CraftingGameTestAccess() {
    }

    public static void build(GameTestHelper h) {
        CraftingGameTests.build(h, true);
        CraftingGameTests.addPatterns(h, CraftingGameTests.planks());
    }

    public static void ready(GameTestHelper h) {
        CraftingGameTests.ready(h);
    }

    public static void store(GameTestHelper h, Map<Item, Long> items) {
        CraftingGameTests.store(h, items);
    }

    /** Checks storage holds exactly what is given. Keep one per test: it waits on its query across ticks. */
    public static final class Stored {
        private final StorageGameTests.Probe<Map<ItemKey, Long>> probe = new StorageGameTests.Probe<>();

        public void expect(GameTestHelper h, Map<Item, Long> items) {
            CraftingGameTests.expectStored(h, probe, items);
        }
    }
}
