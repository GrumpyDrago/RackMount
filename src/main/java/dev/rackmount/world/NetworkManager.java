package dev.rackmount.world;

import dev.rackmount.config.RackmountConfig;
import dev.rackmount.content.block.ControllerBlock;
import dev.rackmount.content.block.ControllerStatus;
import dev.rackmount.content.block.NetworkBlock;
import dev.rackmount.core.network.NetworkIndex;
import dev.rackmount.core.network.NodeKind;
import dev.rackmount.core.network.PortBudget;
import dev.rackmount.core.network.RebuildScheduler;
import dev.rackmount.core.network.Topology;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;

/**
 * The networks of one level (DESIGN.md §4). Main thread only: every entry point checks it
 * (CLAUDE.md rule 1).
 *
 * <p>Block changes and chunk loads/unloads mark positions dirty; once per server tick the debounced
 * batch is rebuilt with one flood fill per affected component. Until Phase 3 adds network threads,
 * the resulting state is also owned by the main thread.
 */
public final class NetworkManager {

    /** One flood fill, for tests and diagnostics. */
    public record RebuildRecord(long gameTime, BlockPos origin, int size, Topology.Status status) {
    }

    private static final int LOG_SIZE = 256;
    private static final Map<ServerLevel, NetworkManager> MANAGERS = new IdentityHashMap<>();

    private final ServerLevel level;
    private final WorldGraphView view;
    private final NetworkIndex<BlockPos> index = new NetworkIndex<>();
    private final Map<Long, Set<BlockPos>> nodesByChunk = new HashMap<>();
    private final Deque<RebuildRecord> log = new ArrayDeque<>();
    private RebuildScheduler<BlockPos> scheduler;
    private long floodFills;

    private NetworkManager(ServerLevel level) {
        this.level = level;
        this.view = new WorldGraphView(level);
    }

    public static NetworkManager get(ServerLevel level) {
        requireMainThread(level);
        return MANAGERS.computeIfAbsent(level, NetworkManager::new);
    }

    static Collection<NetworkManager> all() {
        return List.copyOf(MANAGERS.values());
    }

    static void forget(ServerLevel level) {
        NetworkManager m = MANAGERS.remove(level);
        if (m != null) {
            m.index.clear();
        }
    }

    static void forgetAll() {
        MANAGERS.clear();
    }

    // ---- triggers (DESIGN.md §4: place, remove, chunk load/unload, color change) ---------------

    public void markDirty(BlockPos pos) {
        requireMainThread(level);
        scheduler().request(pos.immutable(), level.getGameTime());
    }

    void chunkUnloaded(ChunkPos chunk) {
        Set<BlockPos> nodes = nodesByChunk.get(chunk.toLong());
        if (nodes != null) {
            for (BlockPos pos : List.copyOf(nodes)) {
                markDirty(pos);
            }
        }
    }

    void chunkLoaded(LevelChunk chunk) {
        LevelChunkSection[] sections = chunk.getSections();
        int baseX = chunk.getPos().getMinBlockX();
        int baseZ = chunk.getPos().getMinBlockZ();
        for (int i = 0; i < sections.length; i++) {
            LevelChunkSection section = sections[i];
            if (section == null || section.hasOnlyAir()
                    || !section.maybeHas(s -> s.getBlock() instanceof NetworkBlock)) {
                continue;
            }
            int baseY = chunk.getSectionYFromSectionIndex(i) << 4;
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        if (section.getBlockState(x, y, z).getBlock() instanceof NetworkBlock) {
                            markDirty(new BlockPos(baseX + x, baseY + y, baseZ + z));
                        }
                    }
                }
            }
        }
    }

    // ---- per tick ------------------------------------------------------------------------------

    void tick() {
        requireMainThread(level);
        if (scheduler == null || !scheduler.hasPending()) {
            return;
        }
        Set<BlockPos> due = scheduler.poll(level.getGameTime());
        if (due.isEmpty()) {
            return;
        }
        NetworkIndex.Result<BlockPos> result = index.rebuild(due, view, RackmountConfig.MAX_NETWORK_BLOCKS.get());
        floodFills += result.floodFills();
        for (NetworkIndex.Network<BlockPos> old : result.removed()) {
            for (BlockPos pos : old.topology().nodes()) {
                Set<BlockPos> inChunk = nodesByChunk.get(ChunkPos.asLong(pos));
                if (inChunk != null && inChunk.remove(pos) && inChunk.isEmpty()) {
                    nodesByChunk.remove(ChunkPos.asLong(pos));
                }
            }
        }
        for (NetworkIndex.Network<BlockPos> network : result.added()) {
            Topology<BlockPos> t = network.topology();
            for (BlockPos pos : t.nodes()) {
                nodesByChunk.computeIfAbsent(ChunkPos.asLong(pos), k -> new HashSet<>()).add(pos);
            }
            BlockPos origin = t.nodes().iterator().next();
            log.addLast(new RebuildRecord(level.getGameTime(), origin, t.size(), t.status()));
            if (log.size() > LOG_SIZE) {
                log.removeFirst();
            }
            showStatus(t);
        }
    }

    /** Updates the controllers' block state. Visual only; uses no neighbour updates. */
    private void showStatus(Topology<BlockPos> topology) {
        ControllerStatus status = ControllerStatus.of(topology.status());
        for (BlockPos pos : topology.controllers()) {
            BlockState state = level.getBlockState(pos);
            if (state.getBlock() instanceof ControllerBlock && state.getValue(ControllerBlock.STATUS) != status) {
                level.setBlock(pos, state.setValue(ControllerBlock.STATUS, status), Block.UPDATE_CLIENTS);
            }
        }
    }

    // ---- queries -------------------------------------------------------------------------------

    public Optional<NetworkIndex.Network<BlockPos>> networkAt(BlockPos pos) {
        requireMainThread(level);
        return Optional.ofNullable(index.networkAt(pos));
    }

    public PortBudget.Allocation<BlockPos> ports(NetworkIndex.Network<BlockPos> network) {
        // No port consumers exist before Phase 5; racks will be listed here.
        return PortBudget.allocate(RackmountConfig.ports(), network.topology().count(NodeKind.SWITCH_RACK), List.of());
    }

    public boolean hasPendingRebuild() {
        return scheduler != null && scheduler.hasPending();
    }

    public long floodFills() {
        return floodFills;
    }

    /** Recent flood fills, oldest first. */
    public List<RebuildRecord> recentRebuilds() {
        return List.copyOf(log);
    }

    private RebuildScheduler<BlockPos> scheduler() {
        if (scheduler == null) {
            scheduler = new RebuildScheduler<>(RackmountConfig.debounceTicks(), RackmountConfig.maxDelayTicks());
        }
        return scheduler;
    }

    private static void requireMainThread(ServerLevel level) {
        if (!level.getServer().isSameThread()) {
            throw new IllegalStateException("Rackmount networks may only be touched on the server thread");
        }
    }
}
