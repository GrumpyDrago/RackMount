package dev.rackmount.world;

import com.mojang.logging.LogUtils;
import com.mojang.serialization.DataResult;
import dev.rackmount.storage.ItemKey;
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
 * <p>A unit mounted in a network is "checked out": its live contents belong to that network's
 * thread, and this registry keeps the contents of the last snapshot. A UUID can be checked out by
 * one network at a time, across all levels ("ID conflict").
 *
 * <p>It also keeps each network's stored energy, by Controller (DESIGN.md §6.2), so storage and
 * energy are written from the same snapshot (§14.2).
 *
 * <p>Entries that cannot be decoded (e.g. items of a removed mod) are kept as raw NBT and written
 * back unchanged: nothing is ever deleted by a load.
 */
public final class StorageRegistry extends SavedData {

    public static final String NAME = "rackmount_storage";
    private static final int FORMAT = 1;
    private static final Logger LOGGER = LogUtils.getLogger();

    private static final class Entry {
        Map<ItemKey, Long> contents = Map.of();
        final List<CompoundTag> undecodable = new ArrayList<>();
        /** Network host id that has it mounted, or 0. Not saved: mounts are rebuilt from the world. */
        long checkedOutBy;
    }

    private final Map<UUID, Entry> entries = new LinkedHashMap<>();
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
    public Map<ItemKey, Long> contents(UUID id) {
        Entry e = entries.get(id);
        return e == null ? Map.of() : e.contents;
    }

    public boolean exists(UUID id) {
        return entries.containsKey(id);
    }

    public Optional<Long> checkedOutBy(UUID id) {
        Entry e = entries.get(id);
        return e == null || e.checkedOutBy == 0 ? Optional.empty() : Optional.of(e.checkedOutBy);
    }

    public boolean anyCheckedOut() {
        for (Entry e : entries.values()) {
            if (e.checkedOutBy != 0) {
                return true;
            }
        }
        return false;
    }

    // ---- ownership -----------------------------------------------------------------------------

    /**
     * Hands a unit's contents to network {@code networkId}. Empty if another network has it
     * mounted (ID conflict). Unknown ids start empty.
     */
    public Optional<Map<ItemKey, Long>> checkOut(UUID id, long networkId) {
        Entry e = entries.computeIfAbsent(id, k -> new Entry());
        if (e.checkedOutBy != 0 && e.checkedOutBy != networkId) {
            return Optional.empty();
        }
        e.checkedOutBy = networkId;
        setDirty();
        return Optional.of(e.contents);
    }

    /** A network returned a unit (unmounted, or the network stopped). */
    public void checkIn(UUID id, long networkId, Map<ItemKey, Long> contents) {
        Entry e = entries.computeIfAbsent(id, k -> new Entry());
        if (e.checkedOutBy != networkId) {
            LOGGER.warn("Storage {} returned by network {} but registered to {}", id, networkId, e.checkedOutBy);
        }
        e.contents = Map.copyOf(contents);
        e.checkedOutBy = 0;
        setDirty();
    }

    /** Applies a network's save snapshot to the units it has mounted. */
    public void applySnapshot(long networkId, Map<UUID, Map<ItemKey, Long>> unitContents) {
        unitContents.forEach((id, contents) -> {
            Entry e = entries.get(id);
            if (e != null && e.checkedOutBy == networkId) {
                e.contents = Map.copyOf(contents);
            }
        });
        setDirty();
    }

    /** Sets contents of a unit no network has mounted (tests, admin tools). */
    public void setContents(UUID id, Map<ItemKey, Long> contents) {
        Entry e = entries.computeIfAbsent(id, k -> new Entry());
        if (e.checkedOutBy != 0) {
            throw new IllegalStateException("storage " + id + " is mounted in network " + e.checkedOutBy);
        }
        e.contents = Map.copyOf(contents);
        setDirty();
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
            ListTag items = new ListTag();
            for (Map.Entry<ItemKey, Long> item : e.contents.entrySet()) {
                DataResult<Tag> key = ItemKey.CODEC.encodeStart(ops, item.getKey());
                if (key.error().isPresent()) {
                    LOGGER.error("Could not save {} x{} in storage {}: {}", item.getKey(), item.getValue(),
                            me.getKey(), key.error().get().message());
                    continue;
                }
                CompoundTag entry = new CompoundTag();
                entry.put("key", key.getOrThrow());
                entry.putLong("count", item.getValue());
                items.add(entry);
            }
            for (CompoundTag raw : e.undecodable) {
                items.add(raw.copy());
            }
            CompoundTag unit = new CompoundTag();
            unit.putUUID("id", me.getKey());
            unit.put("items", items);
            units.add(unit);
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

    public static StorageRegistry load(CompoundTag tag, HolderLookup.Provider registries) {
        StorageRegistry registry = new StorageRegistry();
        RegistryOps<Tag> ops = registries.createSerializationContext(NbtOps.INSTANCE);
        ListTag units = tag.getList("units", Tag.TAG_COMPOUND);
        for (int i = 0; i < units.size(); i++) {
            CompoundTag unit = units.getCompound(i);
            if (!unit.hasUUID("id")) {
                LOGGER.error("Skipping storage entry without id: {}", unit);
                continue;
            }
            UUID id = unit.getUUID("id");
            Entry e = new Entry();
            Map<ItemKey, Long> contents = new HashMap<>();
            ListTag items = unit.getList("items", Tag.TAG_COMPOUND);
            for (int j = 0; j < items.size(); j++) {
                CompoundTag item = items.getCompound(j);
                long count = item.getLong("count");
                DataResult<ItemKey> key = ItemKey.CODEC.parse(ops, item.get("key"));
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
            registry.entries.put(id, e);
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
}
