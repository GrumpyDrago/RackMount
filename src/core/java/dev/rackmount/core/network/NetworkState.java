package dev.rackmount.core.network;

import dev.rackmount.core.power.NetworkPower;
import dev.rackmount.core.storage.NetworkStorage;
import dev.rackmount.core.storage.StorageUnit;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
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
    private final NetworkPower<P> power;

    /** A network without power settings: always online (tests). */
    public NetworkState(long id, Topology<P> topology) {
        this(id, topology, new NetworkPower<>(NetworkPower.Config.none()));
    }

    public NetworkState(long id, Topology<P> topology, NetworkPower<P> power) {
        this.id = id;
        this.topology = topology;
        this.power = power;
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

    /**
     * All mounted storage, powered or not. For bookkeeping (mount, unmount, snapshots); players and
     * machines go through {@link #accessibleItems()}.
     */
    public NetworkStorage<K> items() {
        return items;
    }

    /**
     * Storage as players and machines see it: empty while the network has no power (DESIGN.md §6.4:
     * storage becomes inaccessible, never lost).
     */
    public Optional<NetworkStorage<K>> accessibleItems() {
        return power.online() ? Optional.of(items) : Optional.empty();
    }

    public NetworkPower<P> power() {
        return power;
    }

    /** One network tick. */
    public void tick(long tick) {
        power.tick(tick);
    }

    /**
     * Immutable copy of everything this network persists, taken at one instant (DESIGN.md §14.2,
     * save consistency): its mounted storage units and its stored energy.
     */
    public Snapshot<K> snapshot() {
        power.collectInbox(); // energy already accepted by the Controller is part of this instant
        Map<UUID, Map<K, Long>> units = new HashMap<>();
        for (StorageUnit<K> unit : items.units()) {
            units.put(unit.id(), unit.contents());
        }
        return new Snapshot<>(id, Map.copyOf(units), power.stored());
    }

    /** What a network contributes to a save. */
    public record Snapshot<K>(long networkId, Map<UUID, Map<K, Long>> unitContents, long energy) {
    }
}