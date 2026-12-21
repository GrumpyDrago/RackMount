package dev.rackmount.world;

import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Game-bus wiring for networks. Chunk events may fire off the main thread, so they are only queued
 * here and handled on the next server tick (CLAUDE.md rule 1).
 */
public final class NetworkEvents {

    private record ChunkChange(ServerLevel level, ChunkPos pos, boolean loaded) {
    }

    private static final Queue<ChunkChange> CHUNK_CHANGES = new ConcurrentLinkedQueue<>();

    private NetworkEvents() {
    }

    public static void register(IEventBus gameBus) {
        gameBus.addListener(NetworkEvents::onServerTick);
        gameBus.addListener(NetworkEvents::onChunkLoad);
        gameBus.addListener(NetworkEvents::onChunkUnload);
        gameBus.addListener(NetworkEvents::onLevelUnload);
        gameBus.addListener(NetworkEvents::onServerStopping);
        gameBus.addListener(NetworkEvents::onServerStopped);
        gameBus.addListener((net.neoforged.neoforge.event.AddReloadListenerEvent e) ->
                e.addListener(new dev.rackmount.data.ServerTypes.Loader()));
        gameBus.addListener(NetworkEvents::onDatapackSync);
        if (GAMETEST_SERVER) {
            dev.rackmount.gametest.MockPlayers.register(gameBus);
        }
        // Last, and only if no one cancelled it: the block really stays (DESIGN.md §10, BUILD).
        gameBus.addListener(net.neoforged.bus.api.EventPriority.LOWEST, false,
                net.neoforged.neoforge.event.level.BlockEvent.EntityPlaceEvent.class, NetworkEvents::onPlace);
        gameBus.addListener((net.neoforged.neoforge.event.server.ServerStartedEvent e) ->
                dev.rackmount.data.ServerTypes.refresh()); // the config is loaded now: apply its allow/deny lists
    }

    /**
     * The server config file changed (main thread, next tick): running networks take the new power,
     * port and machine numbers now, and the server type allow/deny lists apply (DESIGN.md §11).
     */
    static void configReloaded(net.minecraft.server.MinecraftServer server) {
        dev.rackmount.data.ServerTypes.refresh();
        sendServerTypes(server.getPlayerList().getPlayers().stream());
        int networks = 0;
        for (NetworkManager manager : NetworkManager.all()) {
            networks += manager.configChanged();
        }
        com.mojang.logging.LogUtils.getLogger().info("Rackmount config reloaded; applied to {} running networks", networks);
    }

    /** A player joined or datapacks reloaded: send the server types (only to clients that know the channel). */
    private static void onDatapackSync(net.neoforged.neoforge.event.OnDatapackSyncEvent event) {
        sendServerTypes(event.getRelevantPlayers());
    }

    private static void sendServerTypes(java.util.stream.Stream<net.minecraft.server.level.ServerPlayer> players) {
        dev.rackmount.packet.ServerTypesPayload payload =
                new dev.rackmount.packet.ServerTypesPayload(dev.rackmount.data.ServerTypes.all());
        players.forEach(player -> {
            if (player.connection.hasChannel(dev.rackmount.packet.ServerTypesPayload.TYPE)) {
                net.neoforged.neoforge.network.PacketDistributor.sendToPlayer(player, payload);
            }
        });
    }

    private static void onChunkLoad(ChunkEvent.Load event) {
        if (event.getLevel() instanceof ServerLevel level) {
            CHUNK_CHANGES.add(new ChunkChange(level, event.getChunk().getPos(), true));
        }
    }

    private static void onChunkUnload(ChunkEvent.Unload event) {
        if (event.getLevel() instanceof ServerLevel level) {
            CHUNK_CHANGES.add(new ChunkChange(level, event.getChunk().getPos(), false));
        }
    }

    private static void onServerTick(ServerTickEvent.Post event) {
        long start = System.nanoTime();
        RuntimeService service = RuntimeService.get(event.getServer());
        ChunkChange change;
        while ((change = CHUNK_CHANGES.poll()) != null) {
            ServerLevel level = change.level();
            if (event.getServer().getLevel(level.dimension()) != level) {
                continue; // level already gone
            }
            NetworkManager manager = NetworkManager.get(level);
            if (change.loaded()) {
                // Re-check: the chunk may have unloaded again since the event.
                LevelChunk chunk = level.getChunkSource().getChunkNow(change.pos().x, change.pos().z);
                if (chunk != null) {
                    manager.chunkLoaded(chunk);
                }
            } else {
                manager.chunkUnloaded(change.pos());
            }
        }
        if (dev.rackmount.config.RackmountConfig.takeReloaded()) {
            configReloaded(event.getServer());
        }
        for (NetworkManager manager : NetworkManager.all()) {
            manager.tick(service);
        }
        dev.rackmount.security.TeamWatch.tick(event.getServer());
        service.endOfTick(start);
        Profiler.tick(event.getServer());
        if (PACE_TESTS) {
            service.paceForTests(20);
        }
    }

    /** Set only in the gameTestServer run (build.gradle); see {@link RuntimeService#paceForTests}. */
    private static final boolean PACE_TESTS = Boolean.getBoolean("rackmount.gametest.pace");
    /** Set only in the GameTest server runs, the benchmark's included (build.gradle). */
    private static final boolean GAMETEST_SERVER = Boolean.getBoolean("rackmount.gametest");

    private static void onPlace(net.neoforged.neoforge.event.level.BlockEvent.EntityPlaceEvent event) {
        if (!(event.getLevel() instanceof ServerLevel level) || event.getEntity() == null) {
            return;
        }
        java.util.List<net.neoforged.neoforge.common.util.BlockSnapshot> placed =
                event instanceof net.neoforged.neoforge.event.level.BlockEvent.EntityMultiPlaceEvent multi
                        ? multi.getReplacedBlockSnapshots() : java.util.List.of(event.getBlockSnapshot());
        for (var snapshot : placed) {
            if (level.getBlockState(snapshot.getPos()).getBlock() instanceof dev.rackmount.content.block.NetworkBlock) {
                NetworkManager.get(level).placedBy(snapshot.getPos().immutable(), event.getEntity());
            }
        }
    }

    private static void onLevelUnload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ServerLevel level) {
            NetworkManager.forget(level);
        }
    }

    /** Before the final save: apply what networks already asked of the world. */
    private static void onServerStopping(ServerStoppingEvent event) {
        RuntimeService.beforeServerStop(event.getServer());
    }

    /** After the final save and level unloads: stop the network threads. */
    private static void onServerStopped(ServerStoppedEvent event) {
        CHUNK_CHANGES.clear();
        Profiler.forgetAll();
        RuntimeService.shutdown(event.getServer());
        NetworkManager.forgetAll();
        dev.rackmount.security.TeamWatch.reset();
    }
}
