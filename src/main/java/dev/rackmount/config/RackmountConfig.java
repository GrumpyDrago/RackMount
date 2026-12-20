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
    public static final ModConfigSpec.IntValue LOAD_BANK_PORTS;
    public static final ModConfigSpec.IntValue STORAGE_RACK_PORTS;
    public static final ModConfigSpec.IntValue TERMINAL_PORTS;

    public static final ModConfigSpec.LongValue CONTROLLER_BUFFER;
    public static final ModConfigSpec.LongValue CONTROLLER_IDLE;
    public static final ModConfigSpec.LongValue SWITCH_RACK_IDLE;
    public static final ModConfigSpec.LongValue LOAD_BANK_DRAW;
    public static final ModConfigSpec.LongValue BATTERY_T1;
    public static final ModConfigSpec.LongValue BATTERY_T2;
    public static final ModConfigSpec.LongValue BATTERY_T3;
    public static final ModConfigSpec.IntValue UPS_MODULE_SLOTS;
    public static final ModConfigSpec.IntValue RESTART_DELAY_TICKS;
    public static final ModConfigSpec.LongValue STORAGE_RACK_IDLE;
    public static final ModConfigSpec.LongValue TERMINAL_IDLE;

    public static final ModConfigSpec.LongValue[] ITEM_STORAGE_CAPACITY = new ModConfigSpec.LongValue[4];
    public static final ModConfigSpec.LongValue[] ITEM_STORAGE_IDLE = new ModConfigSpec.LongValue[4];
    public static final ModConfigSpec.LongValue[] FLUID_STORAGE_BUCKETS = new ModConfigSpec.LongValue[4];
    public static final ModConfigSpec.LongValue[] FLUID_STORAGE_IDLE = new ModConfigSpec.LongValue[4];
    public static final ModConfigSpec.IntValue ITEM_TYPE_LIMIT;
    public static final ModConfigSpec.IntValue FLUID_TYPE_LIMIT;
    public static final ModConfigSpec.IntValue TERMINAL_SYNC_TICKS;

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
        LOAD_BANK_PORTS = b
                .comment("Ports a Load Bank Rack uses.")
                .defineInRange("loadBankRackPorts", 1, 0, 1_000);
        STORAGE_RACK_PORTS = b
                .comment("Ports a Storage Rack uses.")
                .defineInRange("storageRackPorts", 1, 0, 1_000);
        TERMINAL_PORTS = b
                .comment("Ports a Terminal uses.")
                .defineInRange("terminalPorts", 1, 0, 1_000);
        b.pop();

        b.comment("Power in FE (DESIGN.md section 6). Draws are per tick.").push("power");
        CONTROLLER_BUFFER = b
                .comment("Energy the Controller itself stores.")
                .defineInRange("controllerBuffer", 100_000L, 0L, Long.MAX_VALUE / 4);
        CONTROLLER_IDLE = b
                .comment("Controller draw. With the Switch Racks it is the network's infrastructure: if the pool cannot pay it, the whole network has no power.")
                .defineInRange("controllerIdle", 20L, 0L, 1_000_000L);
        SWITCH_RACK_IDLE = b
                .comment("Switch Rack draw. Switch Racks are always critical (part of the infrastructure).")
                .defineInRange("switchRackIdle", 10L, 0L, 1_000_000L);
        LOAD_BANK_DRAW = b
                .comment("Draw of the creative Load Bank Rack, a test load.")
                .defineInRange("loadBankRackDraw", 100L, 0L, 1_000_000_000L);
        BATTERY_T1 = b.comment("Capacity of a Battery Module T1.").defineInRange("batteryModuleT1", 1_000_000L, 0L, Long.MAX_VALUE / 64);
        BATTERY_T2 = b.comment("Capacity of a Battery Module T2.").defineInRange("batteryModuleT2", 4_000_000L, 0L, Long.MAX_VALUE / 64);
        BATTERY_T3 = b.comment("Capacity of a Battery Module T3.").defineInRange("batteryModuleT3", 16_000_000L, 0L, Long.MAX_VALUE / 64);
        UPS_MODULE_SLOTS = b
                .comment("Battery Modules one UPS Rack holds. Lowering it never removes installed modules.")
                .defineInRange("upsModuleSlots", 4, 1, 64);
        RESTART_DELAY_TICKS = b
                .comment("Ticks a rack shut down for lack of power waits before it may restart.")
                .defineInRange("restartDelayTicks", 20, 0, 12_000);
        STORAGE_RACK_IDLE = b
                .comment("Draw of a Storage Rack itself; each installed Storage Server adds its own draw.")
                .defineInRange("storageRackIdle", 4L, 0L, 1_000_000L);
        TERMINAL_IDLE = b
                .comment("Draw of a Terminal.")
                .defineInRange("terminalIdle", 4L, 0L, 1_000_000L);
        b.pop();

        b.comment("Storage Servers (DESIGN.md section 8). Lowering a capacity never deletes contents:",
                "a server over its limits takes no new items until it is back within them.").push("storage");
        long[] itemCapacity = {16_000L, 64_000L, 256_000L, 1_000_000L};
        long[] fluidBuckets = {64L, 256L, 1_024L, 4_096L};
        long[] idle = {2L, 4L, 8L, 16L};
        for (int i = 0; i < 4; i++) {
            int tier = i + 1;
            ITEM_STORAGE_CAPACITY[i] = b.comment("Items an Item Storage Server T" + tier + " holds.")
                    .defineInRange("itemStorageT" + tier, itemCapacity[i], 0L, Long.MAX_VALUE / 4);
            ITEM_STORAGE_IDLE[i] = b.comment("Draw of an Item Storage Server T" + tier + " in a Storage Rack.")
                    .defineInRange("itemStorageIdleT" + tier, idle[i], 0L, 1_000_000L);
            FLUID_STORAGE_BUCKETS[i] = b.comment("Buckets (1,000 mB each) a Fluid Storage Server T" + tier + " holds.")
                    .defineInRange("fluidStorageBucketsT" + tier, fluidBuckets[i], 0L, Long.MAX_VALUE / 4_000);
            FLUID_STORAGE_IDLE[i] = b.comment("Draw of a Fluid Storage Server T" + tier + " in a Storage Rack.")
                    .defineInRange("fluidStorageIdleT" + tier, idle[i], 0L, 1_000_000L);
        }
        ITEM_TYPE_LIMIT = b
                .comment("Different items one Item Storage Server holds.")
                .defineInRange("itemTypeLimit", 63, 1, 100_000);
        FLUID_TYPE_LIMIT = b
                .comment("Different fluids one Fluid Storage Server holds.")
                .defineInRange("fluidTypeLimit", 63, 1, 100_000);
        TERMINAL_SYNC_TICKS = b
                .comment("Ticks between Terminal updates (5 = 4 times a second).")
                .defineInRange("terminalSyncTicks", 5, 1, 200);
        b.pop();

        SPEC = b.build();
    }

    private RackmountConfig() {
    }

    public static PortBudget.Config ports() {
        return new PortBudget.Config(CONTROLLER_BASE_PORTS.get(), PORTS_PER_SWITCH.get(), MAX_SWITCH_RACKS.get());
    }

    /** Capacity of a Battery Module of {@code tier} (1-3). */
    public static long batteryCapacity(int tier) {
        return switch (tier) {
            case 1 -> BATTERY_T1.get();
            case 2 -> BATTERY_T2.get();
            case 3 -> BATTERY_T3.get();
            default -> throw new IllegalArgumentException("no battery tier " + tier);
        };
    }

    /** Debounce settings, keeping the maximum delay at least as long as the debounce. */
    public static int debounceTicks() {
        return REBUILD_DEBOUNCE_TICKS.get();
    }

    public static int maxDelayTicks() {
        return Math.max(REBUILD_MAX_DELAY_TICKS.get(), REBUILD_DEBOUNCE_TICKS.get());
    }
}
