package dev.rackmount.world;

import dev.rackmount.content.blockentity.ServerSlotState;
import dev.rackmount.content.blockentity.StorageRackBlockEntity;
import dev.rackmount.content.item.StorageServerItem;
import dev.rackmount.core.network.NodeKind;
import dev.rackmount.core.network.Topology;
import dev.rackmount.storage.StorageKind;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;

/**
 * Keeps a running network's mounted storage in step with the Storage Servers in its racks
 * (DESIGN.md §8.2). Main thread only.
 *
 * <p>On every change (rack contents, storage priority, topology) it rescans the racks and mounts,
 * moves or unmounts units. A unit that cannot be checked out yet is retried every tick: it is
 * "waiting" while its contents are still on their way back from where it was before, and in
 * "conflict" while another rack holds the same id. A conflict resolves itself once the other copy
 * leaves.
 */
final class StorageMounts {

    /** {@code supply}: what an infinite server supplies, null for a normal one. */
    private record Want(BlockPos rack, int slot, StorageKind<?> kind, long capacity, int typeLimit, int priority,
                        Object supply) {
    }

    private record Mounted(BlockPos rack, int slot, StorageKind<?> kind, int priority, Object supply) {
    }

    private final NetworkManager.Running running;
    private final Map<UUID, Mounted> mounted = new HashMap<>();
    private final Map<UUID, Want> pending = new LinkedHashMap<>();
    private final Map<BlockPos, ServerSlotState[]> states = new HashMap<>();
    boolean dirty = true;

    StorageMounts(NetworkManager.Running running) {
        this.running = running;
    }

    int mountedCount() {
        return mounted.size();
    }

    void tick(ServerLevel level, RuntimeService service) {
        if (dirty) {
            dirty = false;
            rescan(level, service);
        } else if (!pending.isEmpty()) {
            for (Map.Entry<UUID, Want> e : List.copyOf(pending.entrySet())) {
                tryMount(service, e.getKey(), e.getValue());
            }
            push(level);
        }
    }

    private void rescan(ServerLevel level, RuntimeService service) {
        Map<UUID, List<Want>> candidates = new LinkedHashMap<>();
        states.clear();
        for (BlockPos pos : running.topology.positions(NodeKind.RACK)) {
            if (!(LoadedBlocks.blockEntity(level, pos) instanceof StorageRackBlockEntity rack)) {
                continue;
            }
            ServerSlotState[] slotStates = new ServerSlotState[StorageRackBlockEntity.SLOTS];
            Arrays.fill(slotStates, ServerSlotState.EMPTY);
            states.put(pos, slotStates);
            for (int i = 0; i < StorageRackBlockEntity.SLOTS; i++) {
                ItemStack stack = rack.server(i);
                if (!(stack.getItem() instanceof StorageServerItem server)) {
                    continue;
                }
                if (StorageServerItem.id(stack).isEmpty()) {
                    rack.setChanged();
                }
                UUID id = StorageServerItem.ensureId(stack);
                candidates.computeIfAbsent(id, k -> new ArrayList<>()).add(new Want(pos, i, server.kind(),
                        server.capacity(), server.typeLimit(), rack.storagePriority(), server.supply()));
            }
        }

        // One rack per id: keep the one already mounted, else the first found. The rest conflict.
        Map<UUID, Want> winners = new LinkedHashMap<>();
        candidates.forEach((id, list) -> {
            Mounted m = mounted.get(id);
            Want winner = list.get(0);
            if (m != null) {
                for (Want w : list) {
                    if (w.rack().equals(m.rack()) && w.slot() == m.slot()) {
                        winner = w;
                    }
                }
            }
            winners.put(id, winner);
            for (Want w : list) {
                if (w != winner) {
                    states.get(w.rack())[w.slot()] = ServerSlotState.CONFLICT;
                }
            }
        });

        for (Map.Entry<UUID, Mounted> e : List.copyOf(mounted.entrySet())) {
            UUID id = e.getKey();
            Mounted m = e.getValue();
            Want w = winners.get(id);
            if (w == null || w.kind() != m.kind() || !java.util.Objects.equals(w.supply(), m.supply())) {
                service.unmount(running.host, id);
                mounted.remove(id);
            } else if (!w.rack().equals(m.rack()) || w.slot() != m.slot() || w.priority() != m.priority()) {
                service.updateUnit(running.host, id, w.rack(), w.priority());
                mounted.put(id, new Mounted(w.rack(), w.slot(), w.kind(), w.priority(), m.supply()));
            }
        }
        pending.clear();
        winners.forEach((id, w) -> {
            if (mounted.containsKey(id)) {
                states.get(w.rack())[w.slot()] = ServerSlotState.MOUNTED;
            } else {
                tryMount(service, id, w);
            }
        });
        push(level);
    }

    private void tryMount(RuntimeService service, UUID id, Want w) {
        StorageRegistry.Status status = service.mount(running.host, id, w.kind(), w.capacity(), w.typeLimit(),
                w.priority(), w.rack(), w.supply());
        ServerSlotState state;
        switch (status) {
            case OK -> {
                mounted.put(id, new Mounted(w.rack(), w.slot(), w.kind(), w.priority(), w.supply()));
                pending.remove(id);
                state = ServerSlotState.MOUNTED;
            }
            case IN_USE -> {
                pending.put(id, w);
                boolean ours = service.registry().checkedOutBy(id).filter(n -> n == running.host.id()).isPresent();
                state = ours ? ServerSlotState.WAITING : ServerSlotState.CONFLICT;
            }
            default -> {
                pending.remove(id); // the wrong kind never resolves; a rescan tries again
                state = ServerSlotState.CONFLICT;
            }
        }
        ServerSlotState[] slotStates = states.get(w.rack());
        if (slotStates != null) {
            slotStates[w.slot()] = state;
        }
    }

    private void push(ServerLevel level) {
        states.forEach((pos, slotStates) -> {
            if (LoadedBlocks.blockEntity(level, pos) instanceof StorageRackBlockEntity rack) {
                rack.setSlotStates(slotStates);
            }
        });
    }

    /** Racks of a network that does not run show every server as offline. */
    static void showOffline(ServerLevel level, Topology<BlockPos> topology) {
        ServerSlotState[] offline = new ServerSlotState[StorageRackBlockEntity.SLOTS];
        Arrays.fill(offline, ServerSlotState.OFFLINE);
        for (BlockPos pos : topology.positions(NodeKind.RACK)) {
            if (LoadedBlocks.blockEntity(level, pos) instanceof StorageRackBlockEntity rack) {
                rack.setSlotStates(offline);
            }
        }
    }
}
