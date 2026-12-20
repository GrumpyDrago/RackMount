package dev.rackmount.config;

import dev.rackmount.core.network.PortBudget;
import net.neoforged.neoforge.common.ModConfigSpec;

/** Server config (per world). Every gameplay number lives here or in datapacks (CLAUDE.md rule 8). */
public final class RackmountConfig {

    public static final ModConfigSpec SPEC;

    public static final ModConfigSpec.IntValue MAX_NETWORK_BLOCKS;
    public static final ModConfigSpec.IntValue REBUILD_DEBOUNCE_TICKS;
    public static final ModConfigSpec.IntValue REBUILD_MAX_DELAY_TICKS;

    public static final ModConfigSpec.IntValue NETWORK_THREADS;
    public static final ModConfigSpec.IntValue MAX_CATCH_UP_TICKS;
    public static final ModConfigSpec.IntValue EFFECT_BUDGET_MICROS;
    public static final ModConfigSpec.IntValue SAVE_TIMEOUT_MILLIS;
    public static final ModConfigSpec.IntValue SHUTDOWN_TIMEOUT_MILLIS;

    public static final ModConfigSpec.IntValue CONTROLLER_BASE_PORTS;
    public static final ModConfigSpec.IntValue PORTS_PER_SWITCH;
    public static final ModConfigSpec.IntValue MAX_SWITCH_RACKS;

    static {
        ModConfigSpec.Builder b = new ModConfigSpec.Builder();

        b.comment("Network topology (DESIGN.md section 4)").push("network");
        MAX_NETWORK_BLOCKS = b
                .comment("Most blocks (cables included) one network may have. Larger networks stop working.")
                .defineInRange("maxNetworkBlocks", 32_768, 1, 1_000_000);
        REBUILD_DEBOUNCE_TICKS = b
                .comment("Ticks to wait after the last block change before rebuilding a network.")
                .defineInRange("rebuildDebounceTicks", 2, 0, 200);
        REBUILD_MAX_DELAY_TICKS = b
                .comment("Rebuild no later than this many ticks after the first change, even if changes continue.")
                .defineInRange("rebuildMaxDelayTicks", 20, 0, 1_200);
        b.pop();

        b.comment("Network threads (DESIGN.md section 14.2). Thread count applies on the next server start.").push("runtime");
        NETWORK_THREADS = b
                .comment("Worker threads that run networks. Each network stays on one thread.")
                .defineInRange("networkThreads", 2, 1, 64);
        MAX_CATCH_UP_TICKS = b
                .comment("Most missed ticks a lagging network runs at once; the rest are dropped.")
                .defineInRange("maxCatchUpTicks", 20, 1, 1_200);
        EFFECT_BUDGET_MICROS = b
                .comment("Main-thread time per tick for applying network results to the world, in microseconds.")
                .defineInRange("effectBudgetMicros", 2_000, 100, 50_000);
        SAVE_TIMEOUT_MILLIS = b
                .comment("How long a save waits for network snapshots before using the previous one.")
                .defineInRange("saveTimeoutMillis", 500, 10, 30_000);
        SHUTDOWN_TIMEOUT_MILLIS = b
                .comment("How long server stop waits for network threads to finish.")
                .defineInRange("shutdownTimeoutMillis", 5_000, 100, 60_000);
        b.pop();

        b.comment("Network capacity in ports (DESIGN.md section 5)").push("ports");
        CONTROLLER_BASE_PORTS = b
                .comment("Ports the Controller provides.")
                .defineInRange("controllerBasePorts", 16, 0, 1_000_000);
        PORTS_PER_SWITCH = b
                .comment("Ports each Switch Rack adds.")
                .defineInRange("portsPerSwitchRack", 128, 0, 1_000_000);
        MAX_SWITCH_RACKS = b
                .comment("Switch Racks per network that count; extra ones add nothing.")
                .defineInRange("maxSwitchRacks", 96, 0, 10_000);
        b.pop();

        SPEC = b.build();
    }

    private RackmountConfig() {
    }

    public static PortBudget.Config ports() {
        return new PortBudget.Config(CONTROLLER_BASE_PORTS.get(), PORTS_PER_SWITCH.get(), MAX_SWITCH_RACKS.get());
    }

    /** Debounce settings, keeping the maximum delay at least as long as the debounce. */
    public static int debounceTicks() {
        return REBUILD_DEBOUNCE_TICKS.get();
    }

    public static int maxDelayTicks() {
        return Math.max(REBUILD_MAX_DELAY_TICKS.get(), REBUILD_DEBOUNCE_TICKS.get());
    }
}
