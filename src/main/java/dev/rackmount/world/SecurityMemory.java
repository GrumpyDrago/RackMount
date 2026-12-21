package dev.rackmount.world;

import dev.rackmount.core.security.SecurityPolicy;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;

/**
 * The Security Rack that last ruled each network, by Controller, per dimension (DESIGN.md §10). A
 * rack in an unloaded chunk is absent from its network (§4); without this, a network whose Security
 * Rack is far from its Controller would be open to everyone while that chunk is unloaded. Instead
 * the remembered rules apply until the rack's chunk is loaded again and the rack is found gone or
 * cut off. Main thread only.
 */
public final class SecurityMemory extends SavedData {

    public static final String NAME = "rackmount_security";

    /** The ruling rack of a network: where it is, when it was added (oldest rules) and its rules. */
    public record Entry(BlockPos rack, long addedAt, SecurityPolicy policy) {
    }

    private final Map<Long, Entry> byController = new HashMap<>();

    public static SecurityMemory get(ServerLevel level) {
        return level.getDataStorage().computeIfAbsent(new Factory<>(SecurityMemory::new, SecurityMemory::load), NAME);
    }

    public Optional<Entry> get(BlockPos controller) {
        return Optional.ofNullable(byController.get(controller.asLong()));
    }

    public void remember(BlockPos controller, BlockPos rack, long addedAt, SecurityPolicy policy) {
        Entry e = new Entry(rack.immutable(), addedAt, policy);
        if (!e.equals(byController.put(controller.asLong(), e))) {
            setDirty();
        }
    }

    /** The Controllers that remember {@code rack} as their ruler. */
    public java.util.List<BlockPos> controllersRuledBy(BlockPos rack) {
        java.util.List<BlockPos> out = new java.util.ArrayList<>();
        byController.forEach((controller, e) -> {
            if (e.rack().equals(rack)) {
                out.add(BlockPos.of(controller));
            }
        });
        return out;
    }

    public void forget(BlockPos controller) {
        if (byController.remove(controller.asLong()) != null) {
            setDirty();
        }
    }

    public int size() {
        return byController.size();
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        ListTag list = new ListTag();
        byController.forEach((controller, e) -> {
            CompoundTag t = new CompoundTag();
            t.putLong("controller", controller);
            t.putLong("rack", e.rack().asLong());
            t.putLong("added_at", e.addedAt());
            e.policy().owner().ifPresent(owner -> t.putUUID("owner", owner));
            ListTag grants = new ListTag();
            e.policy().grants().forEach((player, mask) -> {
                CompoundTag g = new CompoundTag();
                g.putUUID("player", player);
                g.putInt("mask", mask);
                grants.add(g);
            });
            t.put("grants", grants);
            ListTag teams = new ListTag();
            e.policy().teamGrants().forEach((team, mask) -> {
                CompoundTag g = new CompoundTag();
                g.putString("team", team);
                g.putInt("mask", mask);
                teams.add(g);
            });
            t.put("team_grants", teams); // Phase 21; absent in older saves
            list.add(t);
        });
        tag.put("networks", list);
        return tag;
    }

    public static SecurityMemory load(CompoundTag tag, HolderLookup.Provider registries) {
        SecurityMemory data = new SecurityMemory();
        for (Tag raw : tag.getList("networks", Tag.TAG_COMPOUND)) {
            CompoundTag t = (CompoundTag) raw;
            Map<UUID, Integer> grants = new HashMap<>();
            for (Tag g : t.getList("grants", Tag.TAG_COMPOUND)) {
                CompoundTag gt = (CompoundTag) g;
                if (gt.hasUUID("player")) {
                    grants.merge(gt.getUUID("player"), gt.getInt("mask"), (a, b) -> a | b);
                }
            }
            Map<String, Integer> teams = new HashMap<>();
            for (Tag g : t.getList("team_grants", Tag.TAG_COMPOUND)) {
                CompoundTag gt = (CompoundTag) g;
                if (!gt.getString("team").isEmpty()) {
                    teams.merge(gt.getString("team"), gt.getInt("mask"), (a, b) -> a | b);
                }
            }
            Optional<UUID> owner = t.hasUUID("owner") ? Optional.of(t.getUUID("owner")) : Optional.empty();
            // Only secured rules are ever remembered (a network without a Security Rack has none).
            data.byController.put(t.getLong("controller"), new Entry(BlockPos.of(t.getLong("rack")), t.getLong("added_at"),
                    new SecurityPolicy(true, owner, grants, teams)));
        }
        return data;
    }
}
