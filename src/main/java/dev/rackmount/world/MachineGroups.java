package dev.rackmount.world;

import dev.rackmount.core.processing.MachineGroup;
import dev.rackmount.storage.ItemKey;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;

/**
 * Machine groups of every network (DESIGN.md §7.5), by Controller, saved on the overworld. Main
 * thread only. Breaking a Controller forgets its groups (as its energy). Members are rack positions;
 * a member that is no longer a Machine Rack of the network is ignored until it is removed.
 */
public final class MachineGroups extends SavedData {

    public static final String NAME = "rackmount_groups";
    public static final int MAX_NAME_LENGTH = 32;

    public static final class Network {
        final List<MachineGroup<BlockPos, ItemKey>> groups = new ArrayList<>();
        int nextId = 1;
    }

    private final Map<NetworkKey, Network> networks = new LinkedHashMap<>();
    /** Increases with every change; managers re-check their racks when it does. */
    private int version;

    public static MachineGroups get(MinecraftServer server) {
        return server.overworld().getDataStorage()
                .computeIfAbsent(new Factory<>(MachineGroups::new, MachineGroups::load), NAME);
    }

    public int version() {
        return version;
    }

    public List<MachineGroup<BlockPos, ItemKey>> groups(NetworkKey key) {
        Network n = networks.get(key);
        return n == null ? List.of() : List.copyOf(n.groups);
    }

    public Optional<MachineGroup<BlockPos, ItemKey>> group(NetworkKey key, int id) {
        return groups(key).stream().filter(g -> g.id() == id).findFirst();
    }

    public Optional<MachineGroup<BlockPos, ItemKey>> groupOf(NetworkKey key, BlockPos rack) {
        return groups(key).stream().filter(g -> g.contains(rack)).findFirst();
    }

    /** A new, empty group with the next id. */
    public MachineGroup<BlockPos, ItemKey> create(NetworkKey key, String name, int color, MachineGroup.Mode mode) {
        Network n = networks.computeIfAbsent(key, k -> new Network());
        MachineGroup<BlockPos, ItemKey> g = MachineGroup.of(n.nextId++, clip(name), color, mode);
        n.groups.add(g);
        changed();
        return g;
    }

    /** Replaces the group with the same id. A rack is in one group at most: it leaves any other. */
    public void put(NetworkKey key, MachineGroup<BlockPos, ItemKey> group) {
        Network n = networks.computeIfAbsent(key, k -> new Network());
        for (int i = 0; i < n.groups.size(); i++) {
            MachineGroup<BlockPos, ItemKey> other = n.groups.get(i);
            if (other.id() == group.id()) {
                continue;
            }
            for (BlockPos member : group.members()) {
                if (other.contains(member)) {
                    other = other.withoutMember(member);
                }
            }
            n.groups.set(i, other);
        }
        boolean found = false;
        for (int i = 0; i < n.groups.size(); i++) {
            if (n.groups.get(i).id() == group.id()) {
                n.groups.set(i, group.withName(clip(group.name())));
                found = true;
            }
        }
        if (!found) {
            n.groups.add(group);
            n.nextId = Math.max(n.nextId, group.id() + 1);
        }
        changed();
    }

    public void remove(NetworkKey key, int id) {
        Network n = networks.get(key);
        if (n != null && n.groups.removeIf(g -> g.id() == id)) {
            changed();
        }
    }

    /** The rack is gone or was taken out: it leaves its group. */
    public void removeMember(NetworkKey key, BlockPos rack) {
        Network n = networks.get(key);
        if (n == null) {
            return;
        }
        for (int i = 0; i < n.groups.size(); i++) {
            if (n.groups.get(i).contains(rack)) {
                n.groups.set(i, n.groups.get(i).withoutMember(rack));
                changed();
            }
        }
    }

    public void removeNetwork(NetworkKey key) {
        if (networks.remove(key) != null) {
            changed();
        }
    }

    private void changed() {
        version++;
        setDirty();
    }

    private static String clip(String name) {
        String s = name == null ? "" : name.strip();
        return s.length() > MAX_NAME_LENGTH ? s.substring(0, MAX_NAME_LENGTH) : s;
    }

    // ---- saving ----------------------------------------------------------------------------------

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        ListTag list = new ListTag();
        networks.forEach((key, n) -> {
            CompoundTag nt = new CompoundTag();
            nt.putString("dimension", key.dimension().location().toString());
            nt.putLong("pos", key.controller().asLong());
            nt.putInt("next_id", n.nextId);
            ListTag groups = new ListTag();
            for (MachineGroup<BlockPos, ItemKey> g : n.groups) {
                groups.add(saveGroup(g, registries));
            }
            nt.put("groups", groups);
            list.add(nt);
        });
        tag.put("networks", list);
        return tag;
    }

    private static CompoundTag saveGroup(MachineGroup<BlockPos, ItemKey> g, HolderLookup.Provider registries) {
        CompoundTag t = new CompoundTag();
        t.putInt("id", g.id());
        t.putString("name", g.name());
        t.putInt("color", g.color());
        t.putString("mode", g.mode().name());
        t.putLongArray("members", g.members().stream().mapToLong(BlockPos::asLong).toArray());
        ListTag edges = new ListTag();
        for (MachineGroup.Edge<BlockPos, ItemKey> e : g.edges()) {
            CompoundTag et = new CompoundTag();
            et.putLong("from", e.from().asLong());
            et.putLong("to", e.to().asLong());
            e.filter().flatMap(f -> ItemKey.CODEC.encodeStart(registries.createSerializationContext(NbtOps.INSTANCE), f)
                    .result()).ifPresent(f -> et.put("filter", f));
            edges.add(et);
        }
        t.put("edges", edges);
        return t;
    }

    public static MachineGroups load(CompoundTag tag, HolderLookup.Provider registries) {
        MachineGroups data = new MachineGroups();
        ListTag list = tag.getList("networks", Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            CompoundTag nt = list.getCompound(i);
            ResourceLocation dimension = ResourceLocation.tryParse(nt.getString("dimension"));
            if (dimension == null) {
                continue;
            }
            NetworkKey key = new NetworkKey(ResourceKey.create(Registries.DIMENSION, dimension), BlockPos.of(nt.getLong("pos")));
            Network n = new Network();
            n.nextId = Math.max(1, nt.getInt("next_id"));
            ListTag groups = nt.getList("groups", Tag.TAG_COMPOUND);
            for (int j = 0; j < groups.size(); j++) {
                n.groups.add(loadGroup(groups.getCompound(j), registries));
            }
            data.networks.put(key, n);
        }
        return data;
    }

    private static MachineGroup<BlockPos, ItemKey> loadGroup(CompoundTag t, HolderLookup.Provider registries) {
        MachineGroup.Mode mode;
        try {
            mode = MachineGroup.Mode.valueOf(t.getString("mode"));
        } catch (IllegalArgumentException e) {
            mode = MachineGroup.Mode.PARALLEL;
        }
        List<BlockPos> members = new ArrayList<>();
        for (long p : t.getLongArray("members")) {
            members.add(BlockPos.of(p));
        }
        List<MachineGroup.Edge<BlockPos, ItemKey>> edges = new ArrayList<>();
        ListTag et = t.getList("edges", Tag.TAG_COMPOUND);
        for (int i = 0; i < et.size(); i++) {
            CompoundTag e = et.getCompound(i);
            Optional<ItemKey> filter = e.contains("filter")
                    ? ItemKey.CODEC.parse(registries.createSerializationContext(NbtOps.INSTANCE), e.get("filter")).result()
                    : Optional.empty();
            edges.add(new MachineGroup.Edge<>(BlockPos.of(e.getLong("from")), BlockPos.of(e.getLong("to")), filter));
        }
        return new MachineGroup<>(t.getInt("id"), t.getString("name"), t.getInt("color"), mode, members, edges);
    }
}
