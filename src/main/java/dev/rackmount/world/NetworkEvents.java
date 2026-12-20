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
        for (NetworkManager manager : NetworkManager.all()) {
            manager.tick(service);
        }
        service.endOfTick(start);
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
        RuntimeService.shutdown(event.getServer());
        NetworkManager.forgetAll();
    }
}
