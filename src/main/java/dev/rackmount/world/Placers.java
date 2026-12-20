package dev.rackmount.world;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;

/**
 * Who placed each network block (DESIGN.md §10, BUILD), per dimension. Blocks without an entry
 * (placed before Phase 8, by commands or world generation, or by fake players when
 * {@code allowFakePlayerBuild} is on) count as authorized. Cables have no block entity, so the
 * placer lives here rather than on the block. Main thread only.
 *
 * <p>Saved as one entry per player: the player and a list of packed positions.
 */
public final class Placers extends SavedData {

    public static final String NAME = "rackmount_placers";
    /** Recorded for fake players when they may not build: never has a card, so never BUILD. */
    public static final UUID FAKE_PLAYER = new UUID(0L, 0L);

    private final Map<Long, UUID> placers = new HashMap<>();

    public static Placers get(ServerLevel level) {
        return level.getDataStorage().computeIfAbsent(new Factory<>(Placers::new, Placers::load), NAME);
    }

    public Optional<UUID> placer(BlockPos pos) {
        return Optional.ofNullable(placers.get(pos.asLong()));
    }

    public void set(BlockPos pos, UUID player) {
        if (!player.equals(placers.put(pos.asLong(), player))) {
            setDirty();
        }
    }

    public void remove(BlockPos pos) {
        if (placers.remove(pos.asLong()) != null) {
            setDirty();
        }
    }

    public int size() {
        return placers.size();
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        Map<UUID, List<Long>> byPlayer = new HashMap<>();
        placers.forEach((pos, player) -> byPlayer.computeIfAbsent(player, k -> new ArrayList<>()).add(pos));
        ListTag list = new ListTag();
        byPlayer.forEach((player, positions) -> {
            CompoundTag e = new CompoundTag();
            e.putUUID("player", player);
            e.put("positions", new LongArrayTag(positions));
            list.add(e);
        });
        tag.put("placers", list);
        return tag;
    }

    public static Placers load(CompoundTag tag, HolderLookup.Provider registries) {
        Placers data = new Placers();
        for (Tag t : tag.getList("placers", Tag.TAG_COMPOUND)) {
            CompoundTag e = (CompoundTag) t;
            UUID player = e.getUUID("player");
            for (long pos : e.getLongArray("positions")) {
                data.placers.put(pos, player);
            }
        }
        return data;
    }
}
