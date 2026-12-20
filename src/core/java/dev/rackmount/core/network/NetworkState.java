package dev.rackmount.core.network;

import dev.rackmount.core.power.NetworkPower;
import dev.rackmount.core.processing.MachineLink;
import dev.rackmount.core.processing.Machines;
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
 * <p>Each storage unit may belong to a rack. A unit is enabled only while the network is online
 * and its rack is powered (DESIGN.md Â§6.4: storage of a rack without power or port is
 * inaccessible, never lost). A unit without a rack only needs the network to be online.
 *
 * @param <I> item key type
 * @param <F> fluid key type
 * @param <C> chemical key type
 * @param <P> position type
 */
public class NetworkState<I, F, C, P> {

    private final long id;
    private Topology<P> topology;
    private final NetworkStorage<I> items = new NetworkStorage<>();
    private final NetworkStorage<F> fluids = new NetworkStorage<>();
    private final NetworkStorage<C> chemicals = new NetworkStorage<>();
    private final NetworkPower<P> power;
    /** The rack each mounted unit is in; a null value means "no rack". */
    private final Map<UUID, P> unitRacks = new HashMap<>();
    private long enabledForVersion = -1;
    private boolean racksChanged;
    private final Machines<P> machines = new Machines<>();
    private final MachineLink<P> machineLink;
    private int machineViewTicks;
    private boolean hadMachines;
    /** Ticks between machine view updates for the main thread. */
    private int machineViewInterval = 5;

    /** A network without power settings: always online (tests). */
    public NetworkState(long id, Topology<P> topology) {
        this(id, topology, new NetworkPower<>(NetworkPower.Config.none()));
    }

    public NetworkState(long id, Topology<P> topology, NetworkPower<P> power) {
        this(id, topology, power, new MachineLink<>());
    }

    public NetworkState(long id, Topology<P> topology, NetworkPower<P> power, MachineLink<P> machineLink) {
        this.id = id;
        this.topology = topology;
        this.power = power;
        this.machineLink = machineLink;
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
     * All mounted item storage, enabled or not. For bookkeeping (mount, unmount, snapshots);
     * players and machines go through {@link #accessibleItems()}.
     */
    public NetworkStorage<I> items() {
        return items;
    }

    /** All mounted fluid storage; see {@link #items()}. */
    public NetworkStorage<F> fluids() {
        return fluids;
    }

    /** All mounted chemical storage; see {@link #items()}. */
    public NetworkStorage<C> chemicals() {
        return chemicals;
    }

    /**
     * Item storage as players and machines see it: empty while the network has no power (DESIGN.md
     * Â§6.4: storage becomes inaccessible, never lost). Units of unpowered racks are disabled inside.
     */
    public Optional<NetworkStorage<I>> accessibleItems() {
        return power.online() ? Optional.of(items) : Optional.empty();
    }

    /** Fluid storage as players and machines see it; see {@link #accessibleItems()}. */
    public Optional<NetworkStorage<F>> accessibleFluids() {
        return power.online() ? Optional.of(fluids) : Optional.empty();
    }

    /** Chemical storage as players and machines see it; see {@link #accessibleItems()}. */
    public Optional<NetworkStorage<C>> accessibleChemicals() {
        return power.online() ? Optional.of(chemicals) : Optional.empty();
    }

    public NetworkPower<P> power() {
        return power;
    }

    /** The network's Machine Racks (DESIGN.md §7.4). */
    public Machines<P> machines() {
        return machines;
    }

    /** Ticks between machine views published to the main thread (at least 1). */
    public void setMachineViewInterval(int ticks) {
        this.machineViewInterval = Math.max(1, ticks);
    }

    // ---- storage units in racks ----------------------------------------------------------------

    /** Mounts an item unit in {@code rack} (null: no rack). False if its id is already mounted. */
    public boolean mountItems(StorageUnit<I> unit, int priority, P rack) {
        if (isMounted(unit.id()) || !items.mount(unit, priority, powered(rack))) {
            return false;
        }
        unitRacks.put(unit.id(), rack);
        return true;
    }

    /** Mounts a fluid unit in {@code rack} (null: no rack). False if its id is already mounted. */
    public boolean mountFluids(StorageUnit<F> unit, int priority, P rack) {
        if (isMounted(unit.id()) || !fluids.mount(unit, priority, powered(rack))) {
            return false;
        }
        unitRacks.put(unit.id(), rack);
        return true;
    }

    /** Mounts a chemical unit in {@code rack} (null: no rack). False if its id is already mounted. */
    public boolean mountChemicals(StorageUnit<C> unit, int priority, P rack) {
        if (isMounted(unit.id()) || !chemicals.mount(unit, priority, powered(rack))) {
            return false;
        }
        unitRacks.put(unit.id(), rack);
        return true;
    }

    public boolean isMounted(UUID unit) {
        return items.isMounted(unit) || fluids.isMounted(unit) || chemicals.isMounted(unit);
    }

    public Optional<StorageUnit<I>> unmountItems(UUID unit) {
        Optional<StorageUnit<I>> removed = items.unmount(unit);
        removed.ifPresent(u -> unitRacks.remove(u.id()));
        return removed;
    }

    public Optional<StorageUnit<F>> unmountFluids(UUID unit) {
        Optional<StorageUnit<F>> removed = fluids.unmount(unit);
        removed.ifPresent(u -> unitRacks.remove(u.id()));
        return removed;
    }

    public Optional<StorageUnit<C>> unmountChemicals(UUID unit) {
        Optional<StorageUnit<C>> removed = chemicals.unmount(unit);
        removed.ifPresent(u -> unitRacks.remove(u.id()));
        return removed;
    }

    /** A mounted unit's rack or storage priority changed. */
    public void updateUnit(UUID unit, P rack, int priority) {
        if (!isMounted(unit)) {
            return;
        }
        unitRacks.put(unit, rack);
        items.setPriority(unit, priority);
        fluids.setPriority(unit, priority);
        chemicals.setPriority(unit, priority);
        racksChanged = true;
        refreshEnabled();
    }

    private boolean powered(P rack) {
        return power.online() && (rack == null || power.isPowered(rack));
    }

    /** Enables exactly the units whose rack is powered; cheap when nothing changed. */
    private void refreshEnabled() {
        long version = power.gauge().version();
        if (version == enabledForVersion && !racksChanged) {
            return;
        }
        enabledForVersion = version;
        racksChanged = false;
        unitRacks.forEach((unit, rack) -> {
            boolean on = powered(rack);
            if (!items.setEnabled(unit, on) && !fluids.setEnabled(unit, on)) {
                chemicals.setEnabled(unit, on);
            }
        });
    }

    // ---- ticking and saving --------------------------------------------------------------------

    /**
     * One network tick: machines say what they want to draw, the power pool decides what runs,
     * storage of unpowered racks is disabled, and powered machines move on (their finished ops go to
     * the main thread through the machine link).
     */
    public void tick(long tick) {
        boolean hasMachines = machines.size() > 0;
        if (hasMachines || hadMachines) {
            power.setDraws(machines.draws());
            hadMachines = hasMachines;
        }
        power.tick(tick);
        refreshEnabled();
        if (hasMachines) {
            machines.advance(power::isPowered, machineLink::complete);
        }
        if (++machineViewTicks >= machineViewInterval) {
            machineViewTicks = 0;
            machineLink.publish(machines.views());
        }
    }

    /**
     * Immutable copy of everything this network persists, taken at one instant (DESIGN.md Â§14.2,
     * save consistency): its mounted storage units and its stored energy.
     */
    public Snapshot<I, F, C> snapshot() {
        power.collectInbox(); // energy already accepted by the Controller is part of this instant
        Map<UUID, Map<I, Long>> itemUnits = new HashMap<>();
        for (StorageUnit<I> unit : items.units()) {
            itemUnits.put(unit.id(), unit.contents());
        }
        Map<UUID, Map<F, Long>> fluidUnits = new HashMap<>();
        for (StorageUnit<F> unit : fluids.units()) {
            fluidUnits.put(unit.id(), unit.contents());
        }
        Map<UUID, Map<C, Long>> chemicalUnits = new HashMap<>();
        for (StorageUnit<C> unit : chemicals.units()) {
            chemicalUnits.put(unit.id(), unit.contents());
        }
        return new Snapshot<>(id, Map.copyOf(itemUnits), Map.copyOf(fluidUnits), Map.copyOf(chemicalUnits), power.stored());
    }

    /** What a network contributes to a save. */
    public record Snapshot<I, F, C>(long networkId, Map<UUID, Map<I, Long>> itemUnits,
                                    Map<UUID, Map<F, Long>> fluidUnits, Map<UUID, Map<C, Long>> chemicalUnits, long energy) {
    }
}
