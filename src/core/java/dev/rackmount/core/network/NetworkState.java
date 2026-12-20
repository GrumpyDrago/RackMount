package dev.rackmount.core.network;

import dev.rackmount.core.storage.NetworkStorage;
import dev.rackmount.core.storage.StorageUnit;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Everything one network owns at runtime. Lives on the network's thread only (CLAUDE.md rule 2);
 * other threads see it through commands and immutable snapshots.
 *
 * @param <K> storage key type
 * @param <P> position type
 */
public final class NetworkState<K, P> {

    private final long id;
    private Topology<P> topology;
    private final NetworkStorage<K> items = new NetworkStorage<>();

    public NetworkState(long id, Topology<P> topology) {
        this.id = id;
        this.topology = topology;
    }

    public long id() {
        return id;
    }

    public Topology<P> topology() {
        return topology;
    }

    public void setTopology(Topology<P> topology) {
        this.topology = topology;
    }

    public NetworkStorage<K> items() {
        return items;
    }

    /**
     * Immutable copy of everything this network persists, taken at one instant (DESIGN.md §14.2,
     * save consistency). Today that is the contents of its mounted storage units.
     */
    public Snapshot<K> snapshot() {
        Map<UUID, Map<K, Long>> units = new HashMap<>();
        for (StorageUnit<K> unit : items.units()) {
            units.put(unit.id(), unit.contents());
        }
        return new Snapshot<>(id, Map.copyOf(units));
    }

    /** What a network contributes to a save. */
    public record Snapshot<K>(long networkId, Map<UUID, Map<K, Long>> unitContents) {
    }
}
