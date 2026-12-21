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
    public static final ModConfigSpec.IntValue NETWORK_POLL_MILLIS;
    public static final ModConfigSpec.IntValue NETWORK_SLEEP_AFTER_MILLIS;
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
    public static final ModConfigSpec.IntValue POWER_AVERAGE_TICKS;
    public static final ModConfigSpec.LongValue STORAGE_RACK_IDLE;
    public static final ModConfigSpec.LongValue TERMINAL_IDLE;

    public static final ModConfigSpec.LongValue[] ITEM_STORAGE_CAPACITY = new ModConfigSpec.LongValue[4];
    public static final ModConfigSpec.LongValue[] ITEM_STORAGE_IDLE = new ModConfigSpec.LongValue[4];
    public static final ModConfigSpec.LongValue[] FLUID_STORAGE_BUCKETS = new ModConfigSpec.LongValue[4];
    public static final ModConfigSpec.LongValue[] FLUID_STORAGE_IDLE = new ModConfigSpec.LongValue[4];
    public static final ModConfigSpec.IntValue ITEM_TYPE_LIMIT;
    public static final ModConfigSpec.IntValue FLUID_TYPE_LIMIT;
    public static final ModConfigSpec.LongValue[] CHEMICAL_STORAGE_BUCKETS = new ModConfigSpec.LongValue[4];
    public static final ModConfigSpec.LongValue[] CHEMICAL_STORAGE_IDLE = new ModConfigSpec.LongValue[4];
    public static final ModConfigSpec.LongValue INFINITE_WATER_IDLE;
    public static final ModConfigSpec.LongValue INFINITE_COBBLESTONE_IDLE;
    public static final ModConfigSpec.IntValue CHEMICAL_TYPE_LIMIT;
    public static final ModConfigSpec.IntValue MACHINE_CHEMICAL_TANK_MB;
    public static final ModConfigSpec.IntValue MACHINE_CHEMICAL_RETRY_TICKS;
    public static final ModConfigSpec.IntValue MACHINE_FLUID_TANK_MB;
    public static final ModConfigSpec.IntValue MACHINE_FLUID_OUTPUT_MB;
    public static final ModConfigSpec.IntValue MACHINE_FLUID_RETRY_TICKS;
    public static final ModConfigSpec.IntValue INTERFACE_CHEMICAL_BUFFER_MB;
    public static final ModConfigSpec.IntValue TERMINAL_SYNC_TICKS;

    public static final ModConfigSpec.IntValue MACHINE_RACK_PORTS;
    public static final ModConfigSpec.IntValue INTERFACE_ADAPTER_PORTS;
    public static final ModConfigSpec.IntValue SECURITY_RACK_PORTS;
    public static final ModConfigSpec.LongValue SECURITY_RACK_IDLE;
    public static final ModConfigSpec.IntValue ACCESS_POINT_PORTS;
    public static final ModConfigSpec.LongValue ACCESS_POINT_IDLE;
    public static final ModConfigSpec.IntValue ACCESS_POINT_RANGE;
    public static final ModConfigSpec.IntValue TEAM_RECHECK_TICKS;
    public static final ModConfigSpec.BooleanValue OPS_BYPASS_SECURITY;
    public static final ModConfigSpec.BooleanValue ALLOW_FAKE_PLAYER_BUILD;
    public static final ModConfigSpec.LongValue INTERFACE_ADAPTER_IDLE;
    public static final ModConfigSpec.IntValue ENERGY_INPUT_ADAPTER_PORTS;
    public static final ModConfigSpec.LongValue ENERGY_INPUT_ADAPTER_IDLE;
    public static final ModConfigSpec.LongValue ENERGY_INPUT_ADAPTER_MAX_INPUT;
    public static final ModConfigSpec.IntValue INTERFACE_FLUID_BUFFER_MB;
    public static final ModConfigSpec.IntValue INTERFACE_EXPORT_TICKS;
    public static final ModConfigSpec.IntValue INTERFACE_IDLE_BACKOFF_TICKS;
    public static final ModConfigSpec.IntValue INTERFACE_EXPORT_ITEMS;
    public static final ModConfigSpec.IntValue INTERFACE_EXPORT_MB;
    public static final ModConfigSpec.LongValue MACHINE_RACK_IDLE;
    public static final ModConfigSpec.LongValue GROUP_OVERHEAD;
    public static final ModConfigSpec.IntValue MAX_GROUP_SIZE;
    public static final ModConfigSpec.IntValue SLEEP_AFTER_TICKS;
    public static final ModConfigSpec.DoubleValue SLEEP_IDLE_FRACTION;
    public static final ModConfigSpec.IntValue WAKE_TICKS;
    public static final ModConfigSpec.DoubleValue SPEED_MULTIPLIER;
    public static final ModConfigSpec.DoubleValue ENERGY_MULTIPLIER;
    public static final ModConfigSpec.IntValue MAX_OPS_PER_BATCH;
    public static final ModConfigSpec.IntValue MACHINE_STATUS_TICKS;
    public static final ModConfigSpec.ConfigValue<java.util.List<? extends String>> SERVER_TYPE_ALLOW;
    public static final ModConfigSpec.ConfigValue<java.util.List<? extends String>> SERVER_TYPE_DENY;
    public static final ModConfigSpec.LongValue PATTERN_RACK_IDLE;
    public static final ModConfigSpec.IntValue PATTERN_RACK_PORTS;
    public static final ModConfigSpec.LongValue COMPUTE_RACK_IDLE;
    public static final ModConfigSpec.LongValue COMPUTE_JOB_DRAW;
    public static final ModConfigSpec.IntValue COMPUTE_RACK_PORTS;
    public static final ModConfigSpec.LongValue[] MEMORY_CAPACITY = new ModConfigSpec.LongValue[3];
    public static final ModConfigSpec.IntValue[] COPROCESSOR_JOBS = new ModConfigSpec.IntValue[3];
    public static final ModConfigSpec.IntValue MAX_PLAN_DEPTH;
    public static final ModConfigSpec.IntValue PLAN_TIME_MILLIS;
    public static final ModConfigSpec.IntValue PLANNER_THREADS;
    public static final ModConfigSpec.IntValue MAX_CRAFT_REQUEST;
    public static final ModConfigSpec.IntValue JOB_SYNC_TICKS;
    public static final ModConfigSpec.IntValue JOB_RETURN_RETRY_TICKS;

    public static final ModConfigSpec.IntValue ADMIN_PERMISSION_LEVEL;
    public static final ModConfigSpec.IntValue PROFILER_REFRESH_TICKS;
    public static final ModConfigSpec.IntValue LIST_PAGE_SIZE;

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

        b.comment("Network threads (DESIGN.md section 14.2). The four thread settings apply on the next server start.").push("runtime");
        NETWORK_THREADS = b
                .comment("Worker threads that run networks. Each network stays on one thread.")
                .worldRestart()
                .defineInRange("networkThreads", 2, 1, 64);
        MAX_CATCH_UP_TICKS = b
                .comment("Most missed ticks a lagging network runs at once; the rest are dropped.")
                .worldRestart()
                .defineInRange("maxCatchUpTicks", 20, 1, 1_200);
        NETWORK_POLL_MILLIS = b
                .comment("A busy network thread looks for new ticks and commands this often, in milliseconds, so the",
                        "main thread never has to wake it (a system call). Queries still wake it at once.")
                .worldRestart()
                .defineInRange("networkPollMillis", 5, 1, 20);
        NETWORK_SLEEP_AFTER_MILLIS = b
                .comment("A network thread idle this long stops polling until the main thread wakes it.")
                .worldRestart()
                .defineInRange("networkSleepAfterMillis", 2_000, 50, 60_000);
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
        MACHINE_RACK_PORTS = b
                .comment("Ports a Machine Rack uses.")
                .defineInRange("machineRackPorts", 1, 0, 1_000);
        ENERGY_INPUT_ADAPTER_PORTS = b
                .comment("Ports an Energy Input Adapter uses.")
                .defineInRange("energyInputAdapterPorts", 1, 0, 1_000);
        ENERGY_INPUT_ADAPTER_MAX_INPUT = b
                .comment("FE an Energy Input Adapter takes per tick at most (all its sides together). The pool's free space limits it too.")
                .defineInRange("energyInputAdapterMaxInput", 1_000_000L, 1L, (long) Integer.MAX_VALUE);
        INTERFACE_ADAPTER_PORTS = b
                .comment("Ports each Interface Adapter uses.")
                .defineInRange("interfaceAdapterPorts", 1, 0, 1_000);
        SECURITY_RACK_PORTS = b
                .comment("Ports a Security Rack uses.")
                .defineInRange("securityRackPorts", 0, 0, 1_000);
        ACCESS_POINT_PORTS = b
                .comment("Ports an Access Point Rack uses.")
                .defineInRange("accessPointPorts", 1, 0, 1_000);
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
        POWER_AVERAGE_TICKS = b
                .comment("Ticks a network's energy input and draw are averaged over for its power warning.")
                .defineInRange("powerAverageTicks", 100, 1, 12_000);
        STORAGE_RACK_IDLE = b
                .comment("Draw of a Storage Rack itself; each installed Storage Server adds its own draw.")
                .defineInRange("storageRackIdle", 4L, 0L, 1_000_000L);
        TERMINAL_IDLE = b
                .comment("Draw of a Terminal.")
                .defineInRange("terminalIdle", 4L, 0L, 1_000_000L);
        MACHINE_RACK_IDLE = b
                .comment("Idle draw of a Machine Rack whose server type sets none, or that has no (known) server.")
                .defineInRange("machineRackIdle", 8L, 0L, 1_000_000L);
        INTERFACE_ADAPTER_IDLE = b
                .comment("Draw of each Interface Adapter.")
                .defineInRange("interfaceAdapterIdle", 8L, 0L, 1_000_000L);
        ENERGY_INPUT_ADAPTER_IDLE = b
                .comment("Draw of each Energy Input Adapter.")
                .defineInRange("energyInputAdapterIdle", 0L, 0L, 1_000_000L);
        SECURITY_RACK_IDLE = b
                .comment("Draw of a Security Rack.")
                .defineInRange("securityRackIdle", 8L, 0L, 1_000_000L);
        ACCESS_POINT_IDLE = b
                .comment("Draw of an Access Point Rack.")
                .defineInRange("accessPointIdle", 16L, 0L, 1_000_000L);
        GROUP_OVERHEAD = b
                .comment("Extra idle draw of each Machine Rack in a group beyond the first.")
                .defineInRange("groupOverheadPerMember", 2L, 0L, 1_000_000L);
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
            CHEMICAL_STORAGE_BUCKETS[i] = b.comment("Buckets (1,000 mB each) a Chemical Storage Server T" + tier
                            + " holds (needs Mekanism).")
                    .defineInRange("chemicalStorageBucketsT" + tier, fluidBuckets[i], 0L, Long.MAX_VALUE / 4_000);
            CHEMICAL_STORAGE_IDLE[i] = b.comment("Draw of a Chemical Storage Server T" + tier + " in a Storage Rack.")
                    .defineInRange("chemicalStorageIdleT" + tier, idle[i], 0L, 1_000_000L);
        }
        INFINITE_WATER_IDLE = b.comment("Draw of an Infinite Water Storage Server in a Storage Rack.")
                .defineInRange("infiniteWaterIdle", 8L, 0L, 1_000_000L);
        INFINITE_COBBLESTONE_IDLE = b.comment("Draw of an Infinite Cobblestone Storage Server in a Storage Rack.")
                .defineInRange("infiniteCobblestoneIdle", 8L, 0L, 1_000_000L);
        ITEM_TYPE_LIMIT = b
                .comment("Different items one Item Storage Server holds.")
                .defineInRange("itemTypeLimit", 63, 1, 100_000);
        FLUID_TYPE_LIMIT = b
                .comment("Different fluids one Fluid Storage Server holds.")
                .defineInRange("fluidTypeLimit", 63, 1, 100_000);
        CHEMICAL_TYPE_LIMIT = b
                .comment("Different chemicals one Chemical Storage Server holds.")
                .defineInRange("chemicalTypeLimit", 63, 1, 100_000);
        TERMINAL_SYNC_TICKS = b
                .comment("Ticks between Terminal updates (5 = 4 times a second).")
                .defineInRange("terminalSyncTicks", 5, 1, 200);
        b.pop();

        b.comment("Machine Racks and groups (DESIGN.md section 7)").push("machines");
        MAX_GROUP_SIZE = b
                .comment("Most Machine Racks in one group.")
                .defineInRange("maxGroupSize", 16, 1, 1_000);
        MACHINE_CHEMICAL_TANK_MB = b
                .comment("Chemical tank of a Machine Rack whose server uses a chemical (mB, Mekanism machines).",
                        "The network keeps it topped up; it must hold at least one operation's chemical.")
                .defineInRange("chemicalTankMb", 16_000, 1, 1_000_000);
        MACHINE_CHEMICAL_RETRY_TICKS = b
                .comment("Ticks before a Machine Rack asks the network again for a chemical it had none of.")
                .defineInRange("chemicalRetryTicks", 100, 1, 12_000);
        MACHINE_FLUID_TANK_MB = b
                .comment("Fluid tank of a Machine Rack whose recipes take a fluid (mB).",
                        "The network keeps it topped up; it must hold at least one operation's fluid.")
                .defineInRange("fluidTankMb", 16_000, 1, 1_000_000);
        MACHINE_FLUID_OUTPUT_MB = b
                .comment("Fluid output tank of a Machine Rack whose recipes give a fluid (mB).",
                        "It empties into the network's fluid storage; when it cannot take one more operation's",
                        "fluid the rack waits (output full).")
                .defineInRange("fluidOutputMb", 16_000, 1, 1_000_000);
        MACHINE_FLUID_RETRY_TICKS = b
                .comment("Ticks before a Machine Rack asks the network again for a fluid it had none of.")
                .defineInRange("fluidRetryTicks", 100, 1, 12_000);
        SLEEP_AFTER_TICKS = b
                .comment("A Machine Rack on Auto Sleep that could not run this long goes to sleep.")
                .defineInRange("sleepAfterTicks", 600, 0, 1_000_000);
        SLEEP_IDLE_FRACTION = b
                .comment("Share of its idle draw a sleeping Machine Rack draws.")
                .defineInRange("sleepIdleFraction", 0.1, 0.0, 1.0);
        WAKE_TICKS = b
                .comment("Ticks a sleeping Machine Rack takes to wake before it runs again.")
                .defineInRange("wakeTicks", 40, 0, 12_000);
        SPEED_MULTIPLIER = b
                .comment("Global speed of every Machine Rack (2.0 = twice as fast).")
                .defineInRange("speedMultiplier", 1.0, 0.01, 1_000.0);
        ENERGY_MULTIPLIER = b
                .comment("Global multiplier on every server type's draws.")
                .defineInRange("energyMultiplier", 1.0, 0.0, 1_000.0);
        MAX_OPS_PER_BATCH = b
                .comment("Most operations a Machine Rack may finish before the main thread checks its slots again.")
                .defineInRange("maxOpsPerBatch", 64, 1, 4_096);
        MACHINE_STATUS_TICKS = b
                .comment("Ticks between machine progress updates shown in rack screens.")
                .defineInRange("machineStatusTicks", 5, 1, 200);
        SERVER_TYPE_ALLOW = b
                .comment("If not empty, only these server types (namespace:name) load.")
                .defineListAllowEmpty("serverTypeAllow", java.util.List.of(), () -> "minecraft:furnace",
                        o -> o instanceof String);
        SERVER_TYPE_DENY = b
                .comment("Server types (namespace:name) that never load.")
                .defineListAllowEmpty("serverTypeDeny", java.util.List.of(), () -> "minecraft:furnace",
                        o -> o instanceof String);
        b.pop();

        b.comment("Autocrafting (DESIGN.md section 9)").push("crafting");
        PATTERN_RACK_IDLE = b
                .comment("Draw of a Pattern Rack.")
                .defineInRange("patternRackIdle", 4L, 0L, 1_000_000L);
        PATTERN_RACK_PORTS = b
                .comment("Ports a Pattern Rack uses.")
                .defineInRange("patternRackPorts", 1, 0, 1_000);
        COMPUTE_RACK_IDLE = b
                .comment("Idle draw of a Compute Rack.")
                .defineInRange("computeRackIdle", 16L, 0L, 1_000_000L);
        COMPUTE_JOB_DRAW = b
                .comment("Extra draw of a Compute Rack per crafting job it runs.")
                .defineInRange("computeJobDraw", 32L, 0L, 1_000_000L);
        COMPUTE_RACK_PORTS = b
                .comment("Ports a Compute Rack uses.")
                .defineInRange("computeRackPorts", 2, 0, 1_000);
        long[] memory = {1_000L, 4_000L, 16_000L};
        int[] jobs = {1, 2, 4};
        for (int i = 0; i < 3; i++) {
            int tier = i + 1;
            MEMORY_CAPACITY[i] = b.comment("Items in flight per job a Memory Module T" + tier + " allows (a job's items: what it takes",
                            "from storage plus what it makes; a Compute Rack's modules add up).")
                    .defineInRange("memoryT" + tier, memory[i], 1L, Long.MAX_VALUE / 16);
            COPROCESSOR_JOBS[i] = b.comment("Parallel jobs a Co-processor T" + tier + " runs (a Compute Rack's modules add up).")
                    .defineInRange("coprocessorT" + tier, jobs[i], 1, 1_000);
        }
        MAX_PLAN_DEPTH = b
                .comment("Most patterns nested inside each other in one plan.")
                .defineInRange("maxPlanDepth", 32, 1, 1_000);
        PLAN_TIME_MILLIS = b
                .comment("Time a plan may take before it is reported as too complex (ms).")
                .defineInRange("planTimeMillis", 50, 1, 60_000);
        PLANNER_THREADS = b
                .comment("Threads that plan crafting requests. Applies on the next server start.")
                .worldRestart()
                .defineInRange("plannerThreads", 1, 1, 16);
        MAX_CRAFT_REQUEST = b
                .comment("Most items one crafting request may ask for.")
                .defineInRange("maxCraftRequest", 1_000_000, 1, Integer.MAX_VALUE);
        JOB_SYNC_TICKS = b
                .comment("Ticks between job list updates sent to open Terminals.")
                .defineInRange("jobSyncTicks", 20, 1, 1_200);
        JOB_RETURN_RETRY_TICKS = b
                .comment("Ticks between tries to return a finished or cancelled job's items when storage was full.")
                .defineInRange("jobReturnRetryTicks", 40, 1, 12_000);
        b.pop();

        b.comment("Security and wireless access (DESIGN.md section 10)").push("security");
        OPS_BYPASS_SECURITY = b
                .comment("Server operators (permission level 2+) have every permission on every network.")
                .define("opsBypassSecurity", false);
        ALLOW_FAKE_PLAYER_BUILD = b
                .comment("Blocks placed by fake players (other mods' placers) join secured networks.")
                .define("allowFakePlayerBuild", false);
        ACCESS_POINT_RANGE = b
                .comment("Range of an Access Point Rack for Wireless Terminals (blocks, same dimension).")
                .defineInRange("accessPointRange", 64, 1, 100_000);
        TEAM_RECHECK_TICKS = b
                .comment("Ticks between checks for team changes (FTB Teams, Open Parties and Claims). Permissions follow",
                        "team changes at once; this only re-judges BUILD for blocks already placed.")
                .defineInRange("teamRecheckTicks", 100, 1, 72_000);
        b.pop();

        b.comment("Interface Adapters (DESIGN.md section 14.3)").push("interfaces");
        INTERFACE_FLUID_BUFFER_MB = b
                .comment("Fluid an Interface Adapter's import buffer takes before refusing more (mB).")
                .defineInRange("fluidBufferMb", 16_000, 1, 1_000_000);
        INTERFACE_CHEMICAL_BUFFER_MB = b
                .comment("Chemical an Interface Adapter's import buffer takes before refusing more (mB, Mekanism).")
                .defineInRange("chemicalBufferMb", 16_000, 1, 1_000_000);
        INTERFACE_EXPORT_TICKS = b
                .comment("Ticks between exports while an Interface Adapter is moving things.")
                .defineInRange("exportTicks", 10, 1, 1_200);
        INTERFACE_IDLE_BACKOFF_TICKS = b
                .comment("Longest wait between exports: the wait doubles up to this while nothing moves.")
                .defineInRange("idleBackoffTicks", 100, 1, 12_000);
        INTERFACE_EXPORT_ITEMS = b
                .comment("Most items one export slot moves per export (at most one stack).")
                .defineInRange("exportItems", 64, 1, 64);
        INTERFACE_EXPORT_MB = b
                .comment("Most fluid one export slot moves per export (mB).")
                .defineInRange("exportMb", 4_000, 1, 1_000_000);
        b.pop();

        b.comment("Admin commands and the profiler (DESIGN.md section 16.3)").push("admin");
        ADMIN_PERMISSION_LEVEL = b
                .comment("Permission level needed for /rackmount (2 = operators).")
                .defineInRange("permissionLevel", 2, 0, 4);
        PROFILER_REFRESH_TICKS = b
                .comment("How often an open profiler screen is refreshed (ticks).")
                .defineInRange("profilerRefreshTicks", 20, 5, 1_200);
        LIST_PAGE_SIZE = b
                .comment("Lines per page of /rackmount networks and /rackmount storage list.")
                .defineInRange("listPageSize", 10, 1, 100);
        b.pop();

        SPEC = b.build();
    }

    private RackmountConfig() {
    }

    private static final java.util.concurrent.atomic.AtomicBoolean RELOADED = new java.util.concurrent.atomic.AtomicBoolean();

    /**
     * Any thread: the config file changed while the server runs ({@code ModConfigEvent.Reloading}
     * fires off the main thread). The next server tick applies it ({@link #takeReloaded()}).
     */
    public static void markReloaded() {
        RELOADED.set(true);
    }

    /** Main thread: whether the config changed since the last call. */
    public static boolean takeReloaded() {
        return RELOADED.getAndSet(false);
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

    /** Memory of a Memory Module of {@code tier} (1-3). */
    public static long memoryCapacity(int tier) {
        return MEMORY_CAPACITY[tier - 1].get();
    }

    /** Parallel jobs of a Co-processor of {@code tier} (1-3). */
    public static int coprocessorJobs(int tier) {
        return COPROCESSOR_JOBS[tier - 1].get();
    }

    /** Debounce settings, keeping the maximum delay at least as long as the debounce. */
    public static int debounceTicks() {
        return REBUILD_DEBOUNCE_TICKS.get();
    }

    public static int maxDelayTicks() {
        return Math.max(REBUILD_MAX_DELAY_TICKS.get(), REBUILD_DEBOUNCE_TICKS.get());
    }
}
