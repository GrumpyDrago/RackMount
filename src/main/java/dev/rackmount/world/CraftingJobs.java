package dev.rackmount.world;

import com.mojang.logging.LogUtils;
import dev.rackmount.core.crafting.CraftJob;
import dev.rackmount.core.crafting.Pattern;
import dev.rackmount.crafting.EncodedPattern;
import dev.rackmount.storage.ItemKey;
import java.util.ArrayList;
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
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Containers;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.saveddata.SavedData;
import org.slf4j.Logger;

/**
 * The crafting jobs of every network (DESIGN.md §9.3, §9.4), by Controller, saved on the overworld.
 * Main thread only. A job keeps its own patterns, crafts left and every item it holds, so it
 * survives restarts and changes to the Pattern Racks. Batches that were running start over after a
 * load (their inputs are part of the saved items).
 */
public final class CraftingJobs extends SavedData {

    public static final String NAME = "rackmount_jobs";
    private static final Logger LOGGER = LogUtils.getLogger();

    /** A job and who asked for it. */
    public static final class Entry {
        final CraftJob<ItemKey, EncodedPattern> job;
        final UUID requester;
        final String requesterName;

        Entry(CraftJob<ItemKey, EncodedPattern> job, UUID requester, String requesterName) {
            this.job = job;
            this.requester = requester;
            this.requesterName = requesterName;
        }

        public CraftJob<ItemKey, EncodedPattern> job() {
            return job;
        }

        public String requesterName() {
            return requesterName;
        }
    }

    private static final class Network {
        final List<Entry> jobs = new ArrayList<>();
        long nextId = 1;
    }

    private final Map<NetworkKey, Network> networks = new LinkedHashMap<>();

    public static CraftingJobs get(MinecraftServer server) {
        CraftingJobs jobs = cached;
        if (jobs != null && cachedFor == server) {
            return jobs; // asked every tick by every network (DESIGN.md §16.6)
        }
        jobs = server.overworld().getDataStorage().computeIfAbsent(new Factory<>(CraftingJobs::new, CraftingJobs::load), NAME);
        cached = jobs;
        cachedFor = server;
        return jobs;
    }

    /** Main thread only: the instance of the running server (a new server loads its own). */
    private static CraftingJobs cached;
    private static MinecraftServer cachedFor;

    public List<Entry> jobs(NetworkKey key) {
        Network n = networks.get(key);
        return n == null ? List.of() : List.copyOf(n.jobs);
    }

    public Optional<Entry> job(NetworkKey key, long id) {
        return jobs(key).stream().filter(e -> e.job.id() == id).findFirst();
    }

    public long nextId(NetworkKey key) {
        Network n = networks.computeIfAbsent(key, k -> new Network());
        setDirty();
        return n.nextId++;
    }

    public void add(NetworkKey key, CraftJob<ItemKey, EncodedPattern> job, UUID requester, String requesterName) {
        networks.computeIfAbsent(key, k -> new Network()).jobs.add(new Entry(job, requester, requesterName));
        setDirty();
    }

    /** The job is done and holds nothing any more. */
    public void remove(NetworkKey key, long id) {
        Network n = networks.get(key);
        if (n != null && n.jobs.removeIf(e -> e.job.id() == id)) {
            setDirty();
        }
    }

    /** Any job changed (items or progress): written at the next save. */
    public void changed() {
        setDirty();
    }

    /**
     * The Controller was broken: its jobs end and everything they hold is dropped there, so no item
     * is lost.
     */
    public void removeNetwork(NetworkKey key, ServerLevel level) {
        Network n = networks.remove(key);
        if (n == null) {
            return;
        }
        BlockPos at = key.controller();
        for (Entry e : n.jobs) {
            e.job.cancel();
            e.job.takeBuffer().forEach((k, amount) -> drop(level, at, k, amount));
        }
        setDirty();
    }

    static void drop(ServerLevel level, BlockPos at, ItemKey key, long amount) {
        int max = key.toStack(1).getMaxStackSize();
        while (amount > 0) {
            int n = (int) Math.min(max, amount);
            Containers.dropItemStack(level, at.getX() + 0.5, at.getY() + 0.5, at.getZ() + 0.5, key.toStack(n));
            amount -= n;
        }
    }

    // ---- saving ----------------------------------------------------------------------------------

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        var ops = registries.createSerializationContext(NbtOps.INSTANCE);
        ListTag list = new ListTag();
        networks.forEach((key, n) -> {
            CompoundTag nt = new CompoundTag();
            nt.putString("dimension", key.dimension().location().toString());
            nt.putLong("pos", key.controller().asLong());
            nt.putLong("next_id", n.nextId);
            ListTag jobs = new ListTag();
            for (Entry e : n.jobs) {
                jobs.add(saveJob(e, ops));
            }
            nt.put("jobs", jobs);
            list.add(nt);
        });
        tag.put("networks", list);
        return tag;
    }

    private static CompoundTag saveJob(Entry e, com.mojang.serialization.DynamicOps<Tag> ops) {
        CraftJob<ItemKey, EncodedPattern> job = e.job;
        CompoundTag t = new CompoundTag();
        t.putLong("id", job.id());
        ItemKey.CODEC.encodeStart(ops, job.target()).result().ifPresent(k -> t.put("target", k));
        t.putLong("amount", job.amount());
        t.putLong("total", job.totalCrafts());
        t.putBoolean("cancelled", job.cancelled());
        if (e.requester != null) {
            t.putUUID("requester", e.requester);
        }
        t.putString("requester_name", e.requesterName == null ? "" : e.requesterName);
        ListTag steps = new ListTag();
        for (CraftJob.Step<ItemKey, EncodedPattern> s : job.steps()) {
            CompoundTag st = new CompoundTag();
            EncodedPattern.CODEC.encodeStart(ops, s.pattern().data()).result().ifPresent(p -> st.put("pattern", p));
            st.putLong("remaining", s.remaining());
            steps.add(st);
        }
        t.put("steps", steps);
        t.put("items", saveItems(job.contents(), ops));
        return t;
    }

    static ListTag saveItems(Map<ItemKey, Long> items, com.mojang.serialization.DynamicOps<Tag> ops) {
        ListTag list = new ListTag();
        items.forEach((k, v) -> ItemKey.CODEC.encodeStart(ops, k).result().ifPresent(kt -> {
            CompoundTag it = new CompoundTag();
            it.put("key", kt);
            it.putLong("amount", v);
            list.add(it);
        }));
        return list;
    }

    public static CraftingJobs load(CompoundTag tag, HolderLookup.Provider registries) {
        var ops = registries.createSerializationContext(NbtOps.INSTANCE);
        CraftingJobs data = new CraftingJobs();
        ListTag list = tag.getList("networks", Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            CompoundTag nt = list.getCompound(i);
            ResourceLocation dimension = ResourceLocation.tryParse(nt.getString("dimension"));
            if (dimension == null) {
                continue;
            }
            NetworkKey key = new NetworkKey(ResourceKey.create(Registries.DIMENSION, dimension), BlockPos.of(nt.getLong("pos")));
            Network n = new Network();
            n.nextId = Math.max(1, nt.getLong("next_id"));
            ListTag jobs = nt.getList("jobs", Tag.TAG_COMPOUND);
            for (int j = 0; j < jobs.size(); j++) {
                loadJob(jobs.getCompound(j), ops).ifPresent(n.jobs::add);
            }
            data.networks.put(key, n);
        }
        return data;
    }

    private static Optional<Entry> loadJob(CompoundTag t, com.mojang.serialization.DynamicOps<Tag> ops) {
        Optional<ItemKey> target = ItemKey.CODEC.parse(ops, t.get("target")).result();
        Map<ItemKey, Long> items = loadItems(t.getList("items", Tag.TAG_COMPOUND), ops);
        List<Pattern<ItemKey, EncodedPattern>> patterns = new ArrayList<>();
        List<Long> remaining = new ArrayList<>();
        ListTag steps = t.getList("steps", Tag.TAG_COMPOUND);
        boolean broken = target.isEmpty();
        for (int i = 0; i < steps.size(); i++) {
            CompoundTag st = steps.getCompound(i);
            Optional<EncodedPattern> p = EncodedPattern.CODEC.parse(ops, st.get("pattern")).result().filter(EncodedPattern::valid);
            if (p.isEmpty()) {
                broken = true; // an item of the pattern no longer exists: the job is cancelled below
                continue;
            }
            patterns.add(CraftingWork.pattern(p.get(), 0, 0));
            remaining.add(st.getLong("remaining"));
        }
        if (target.isEmpty() && items.isEmpty()) {
            return Optional.empty();
        }
        ItemKey key = target.orElseGet(() -> items.keySet().iterator().next());
        UUID requester = t.hasUUID("requester") ? t.getUUID("requester") : null;
        CraftJob<ItemKey, EncodedPattern> job = new CraftJob<>(t.getLong("id"), key, t.getLong("amount"), patterns,
                remaining, items, t.getLong("total"), t.getBoolean("cancelled") || broken);
        if (broken) {
            LOGGER.warn("Crafting job {} could not be fully loaded; it is cancelled and returns its items", job.id());
        }
        return Optional.of(new Entry(job, requester, t.getString("requester_name")));
    }

    static Map<ItemKey, Long> loadItems(ListTag list, com.mojang.serialization.DynamicOps<Tag> ops) {
        Map<ItemKey, Long> items = new LinkedHashMap<>();
        for (int i = 0; i < list.size(); i++) {
            CompoundTag it = list.getCompound(i);
            long amount = it.getLong("amount");
            ItemKey.CODEC.parse(ops, it.get("key")).result().filter(k -> amount > 0)
                    .ifPresent(k -> items.merge(k, amount, Long::sum));
        }
        return items;
    }

    /** Stacks for {@code items}, at most a stack each (for screens and tests). */
    static List<ItemStack> stacks(Map<ItemKey, Long> items) {
        List<ItemStack> out = new ArrayList<>();
        items.forEach((k, v) -> out.add(k.toStack((int) Math.min(Integer.MAX_VALUE, v))));
        return out;
    }
}
