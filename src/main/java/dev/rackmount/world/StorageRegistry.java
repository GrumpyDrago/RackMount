package dev.rackmount.world;

import com.mojang.logging.LogUtils;
import com.mojang.serialization.DataResult;
import dev.rackmount.storage.ItemKey;
import dev.rackmount.storage.StorageKind;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;
import org.slf4j.Logger;

/**
 * Contents of every storage server, by UUID (DESIGN.md §8.2), saved on the overworld. Main thread
 * only.
 *
 * <p>Each entry has a kind (items or fluids, fixed when it is created). A unit mounted in a network
 * is "checked out": its live contents belong to that network's thread, and this registry keeps the
 * contents of the last snapshot. A UUID can be checked out once at a time, across all levels and
 * networks ("ID conflict"); it is free again only when its contents are checked back in.
 *
 * <p>It also keeps each network's stored energy, by Controller (DESIGN.md §6.2), so storage and
 * energy are written from the same snapshot (§14.2).
 *
 * <p>Entries that cannot be decoded (e.g. items of a removed mod) are kept as raw NBT and written
 * back unchanged: nothing is ever deleted by a load.
 */
public final class StorageRegistry extends SavedData {

    public static final String NAME = "rackmount_storage";
    /** 1: items only (no "kind"); 2: every unit has a "kind". */
    private static final int FORMAT = 2;
    private static final Logger LOGGER = LogUtils.getLogger();

    /** Why a check-out was refused, or OK. */
    public enum Status {
        OK,
        /** Another rack (in any network) has it, or it is still being returned. */
        IN_USE,
        /** The UUID belongs to the other kind (e.g. an item server's id on a fluid server). */
        WRONG_KIND
    }

    /** Result of {@link #checkOut}: the contents handed to the network if {@code status} is OK. */
    public record CheckOut<K>(Status status, Map<K, Long> contents) {
    }

    private static final class Entry {
        final StorageKind<?> kind;
        Map<?, Long> contents = Map.of();
        final List<CompoundTag> undecodable = new ArrayList<>();
        /** Network host id that has it mounted, or 0. Not saved: mounts are rebuilt from the world. */
        long checkedOutBy;

        Entry(StorageKind<?> kind) {
            this.kind = kind;
        }
    }

    private final Map<UUID, Entry> entries = new LinkedHashMap<>();
    /** Units of a kind this version does not know; written back unchanged. */
    private final List<CompoundTag> undecodableUnits = new ArrayList<>();
    private final Map<NetworkKey, Long> networkEnergy = new LinkedHashMap<>();
    /** Network entries that could not be read; written back unchanged. */
    private final List<CompoundTag> undecodableNetworks = new ArrayList<>();
    /** Collects network snapshots right before writing (set by the runtime service). */
    private Runnable beforeSave = () -> { };

    public static StorageRegistry get(MinecraftServer server) {
        return server.overworld().getDataStorage()
                .computeIfAbsent(new Factory<>(StorageRegistry::new, StorageRegistry::load), NAME);
    }

    void setBeforeSave(Runnable beforeSave) {
        this.beforeSave = beforeSave;
    }

    // ---- queries -------------------------------------------------------------------------------

    /** Last known contents (for a mounted unit: as of the last snapshot). */
    public Map<?, Long> contents(UUID id) {
        Entry e = entries.get(id);
        return e == null ? Map.of() : e.contents;
    }

    /** The entry's kind, if it exists. */
    public Optional<StorageKind<?>> kind(UUID id) {
        Entry e = entries.get(id);
        return e == null ? Optional.empty() : Optional.of(e.kind);
    }

    public boolean exists(UUID id) {
        return entries.containsKey(id);
    }

    public Optional<Long> checkedOutBy(UUID id) {
        Entry e = entries.get(id);
        return e == null || e.checkedOutBy == 0 ? Optional.empty() : Optional.of(e.checkedOutBy);
    }

    /** Asked every tick: a count, not a scan of every unit (a world may hold thousands; DESIGN.md §16.6). */
    public boolean anyCheckedOut() {
        return checkedOut > 0;
    }

    /** Units checked out now. Changed only by {@link #setCheckedOut}. */
    private int checkedOut;

    private void setCheckedOut(Entry e, long networkId) {
        if ((e.checkedOutBy != 0) != (networkId != 0)) {
            checkedOut += networkId != 0 ? 1 : -1;
        }
        e.checkedOutBy = networkId;
    }

    // ---- ownership -----------------------------------------------------------------------------

    /**
     * Hands a unit's contents to network {@code networkId}. Refused while anyone has it checked out
     * (also the same network: its live contents are on the network thread until checked in) or if
     * the id belongs to the other kind. Unknown ids start empty, as {@code kind}.
     */
    @SuppressWarnings("unchecked")
    public <K> CheckOut<K> checkOut(UUID id, StorageKind<K> kind, long networkId) {
        Entry e = entries.computeIfAbsent(id, k -> new Entry(kind));
        if (e.kind != kind) {
            return new CheckOut<>(Status.WRONG_KIND, Map.of());
        }
        if (e.checkedOutBy != 0) {
            return new CheckOut<>(Status.IN_USE, Map.of());
        }
        setCheckedOut(e, networkId);
        setDirty();
        return new CheckOut<>(Status.OK, (Map<K, Long>) e.contents);
    }

    /** A network returned a unit (unmounted, or the network stopped). */
    public void checkIn(UUID id, long networkId, Map<?, Long> contents) {
        Entry e = entries.get(id);
        if (e == null) {
            LOGGER.error("Storage {} returned by network {} but never checked out; keeping it as items", id, networkId);
            e = new Entry(StorageKind.ITEM);
            entries.put(id, e);
        } else if (e.checkedOutBy != networkId) {
            LOGGER.warn("Storage {} returned by network {} but registered to {}", id, networkId, e.checkedOutBy);
        }
        e.contents = Map.copyOf(contents);
        setCheckedOut(e, 0);
        setDirty();
    }

    /** Applies a network's save snapshot to the units it has mounted. */
    public void applySnapshot(long networkId, Map<UUID, ? extends Map<?, Long>> unitContents) {
        unitContents.forEach((id, contents) -> {
            Entry e = entries.get(id);
            if (e != null && e.checkedOutBy == networkId) {
                e.contents = Map.copyOf(contents);
            }
        });
        setDirty();
    }

    /** Sets the item contents of a unit no network has mounted (tests, admin tools). */
    public void setContents(UUID id, Map<ItemKey, Long> contents) {
        setContents(id, StorageKind.ITEM, contents);
    }

    /** Sets the contents of a unit no network has mounted, making it of {@code kind}. */
    public <K> void setContents(UUID id, StorageKind<K> kind, Map<K, Long> contents) {
        Entry old = entries.get(id);
        if (old != null && old.checkedOutBy != 0) {
            throw new IllegalStateException("storage " + id + " is mounted in network " + old.checkedOutBy);
        }
        Entry e = old != null && old.kind == kind ? old : new Entry(kind);
        e.contents = Map.copyOf(contents);
        entries.put(id, e);
        setDirty();
    }

    // ---- admin (DESIGN.md §8.2) -----------------------------------------------------------------

    /** Every unit's id, in the order they were first seen. */
    public List<UUID> ids() {
        return List.copyOf(entries.keySet());
    }

    /** Amount stored in a unit (as of the last snapshot if mounted). */
    public long storedTotal(UUID id) {
        long sum = 0;
        for (long v : contents(id).values()) {
            sum += v;
        }
        return sum;
    }

    /**
     * Deletes a unit's data ({@code /rackmount storage purge}). Refused while a network has it
     * mounted. A Storage Server item with this id, if one still exists, starts empty.
     */
    public boolean purge(UUID id) {
        Entry e = entries.get(id);
        if (e == null || e.checkedOutBy != 0) {
            return false;
        }
        entries.remove(id);
        setDirty();
        return true;
    }

    // ---- network energy ------------------------------------------------------------------------

    /** Energy a network had when last saved or stopped; 0 if unknown. */
    public long networkEnergy(NetworkKey key) {
        return networkEnergy.getOrDefault(key, 0L);
    }

    public void setNetworkEnergy(NetworkKey key, long energy) {
        if (energy <= 0) {
            removeNetwork(key);
            return;
        }
        Long old = networkEnergy.put(key, energy);
        if (old == null || old != energy) {
            setDirty();
        }
    }

    public void removeNetwork(NetworkKey key) {
        if (networkEnergy.remove(key) != null) {
            setDirty();
        }
    }

    /** Raw entries kept because they could not be decoded. */
    public List<CompoundTag> undecodable(UUID id) {
        Entry e = entries.get(id);
        return e == null ? List.of() : List.copyOf(e.undecodable);
    }

    // ---- persistence ---------------------------------------------------------------------------

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        beforeSave.run();
        RegistryOps<Tag> ops = registries.createSerializationContext(NbtOps.INSTANCE);
        ListTag units = new ListTag();
        for (Map.Entry<UUID, Entry> me : entries.entrySet()) {
            Entry e = me.getValue();
            CompoundTag unit = new CompoundTag();
            unit.putUUID("id", me.getKey());
            unit.putString("kind", e.kind.name());
            unit.put("items", encode(e, e.kind, ops, me.getKey()));
            units.add(unit);
        }
        for (CompoundTag raw : undecodableUnits) {
            units.add(raw.copy());
        }
        ListTag networks = new ListTag();
        for (Map.Entry<NetworkKey, Long> me : networkEnergy.entrySet()) {
            CompoundTag n = new CompoundTag();
            n.putString("dimension", me.getKey().dimension().location().toString());
            n.putLong("pos", me.getKey().controller().asLong());
            n.putLong("energy", me.getValue());
            networks.add(n);
        }
        for (CompoundTag raw : undecodableNetworks) {
            networks.add(raw.copy());
        }
        tag.putInt("format", FORMAT);
        tag.put("units", units);
        tag.put("networks", networks);
        return tag;
    }

    @SuppressWarnings("unchecked")
    private static <K> ListTag encode(Entry e, StorageKind<K> kind, RegistryOps<Tag> ops, UUID id) {
        ListTag list = new ListTag();
        for (Map.Entry<K, Long> item : ((Map<K, Long>) e.contents).entrySet()) {
            DataResult<Tag> key = kind.codec().encodeStart(ops, item.getKey());
            if (key.error().isPresent()) {
                LOGGER.error("Could not save {} x{} in storage {}: {}", item.getKey(), item.getValue(), id,
                        key.error().get().message());
                continue;
            }
            CompoundTag entry = new CompoundTag();
            entry.put("key", key.getOrThrow());
            entry.putLong("count", item.getValue());
            list.add(entry);
        }
        for (CompoundTag raw : e.undecodable) {
            list.add(raw.copy());
        }
        return list;
    }

    public static StorageRegistry load(CompoundTag tag, HolderLookup.Provider registries) {
        StorageRegistry registry = new StorageRegistry();
        RegistryOps<Tag> ops = registries.createSerializationContext(NbtOps.INSTANCE);
        ListTag units = tag.getList("units", Tag.TAG_COMPOUND);
        for (int i = 0; i < units.size(); i++) {
            CompoundTag unit = units.getCompound(i);
            if (!unit.hasUUID("id")) {
                LOGGER.error("Keeping storage entry without id unchanged: {}", unit);
                registry.undecodableUnits.add(unit.copy());
                continue;
            }
            StorageKind<?> kind = unit.contains("kind") ? StorageKind.byName(unit.getString("kind")) : StorageKind.ITEM;
            if (kind == null) {
                LOGGER.error("Keeping storage {} of unknown kind '{}' unchanged", unit.getUUID("id"), unit.getString("kind"));
                registry.undecodableUnits.add(unit.copy());
                continue;
            }
            UUID id = unit.getUUID("id");
            registry.entries.put(id, decode(kind, unit.getList("items", Tag.TAG_COMPOUND), ops, id));
        }
        ListTag networks = tag.getList("networks", Tag.TAG_COMPOUND);
        for (int i = 0; i < networks.size(); i++) {
            CompoundTag n = networks.getCompound(i);
            ResourceLocation dimension = ResourceLocation.tryParse(n.getString("dimension"));
            if (dimension == null || !n.contains("pos") || n.getLong("energy") <= 0) {
                registry.undecodableNetworks.add(n.copy());
                LOGGER.warn("Keeping unreadable network energy entry: {}", n);
                continue;
            }
            registry.networkEnergy.put(new NetworkKey(ResourceKey.create(Registries.DIMENSION, dimension),
                    BlockPos.of(n.getLong("pos"))), n.getLong("energy"));
        }
        return registry;
    }

    private static <K> Entry decode(StorageKind<K> kind, ListTag items, RegistryOps<Tag> ops, UUID id) {
        Entry e = new Entry(kind);
        Map<K, Long> contents = new HashMap<>();
        for (int j = 0; j < items.size(); j++) {
            CompoundTag item = items.getCompound(j);
            long count = item.getLong("count");
            DataResult<K> key = kind.codec().parse(ops, item.get("key"));
            if (key.result().isPresent() && count > 0 && !contents.containsKey(key.result().get())) {
                contents.put(key.result().get(), count);
            } else {
                // Keep it exactly as it was; never drop items on load.
                e.undecodable.add(item.copy());
                LOGGER.warn("Keeping undecodable entry in storage {}: {}", id,
                        key.error().map(DataResult.Error::message).orElse("count " + count));
            }
        }
        e.contents = Map.copyOf(contents);
        return e;
    }
}
