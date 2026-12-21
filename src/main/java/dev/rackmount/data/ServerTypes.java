package dev.rackmount.data;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.mojang.logging.LogUtils;
import com.mojang.serialization.JsonOps;
import dev.rackmount.config.RackmountConfig;
import dev.rackmount.processing.MachineHandlers;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.SimpleJsonResourceReloadListener;
import net.minecraft.util.profiling.ProfilerFiller;
import net.neoforged.fml.ModList;
import org.slf4j.Logger;

/**
 * The loaded server types (DESIGN.md §7.2): an immutable index, replaced on every datapack reload.
 * The server reads {@link #get}; clients get a copy for tooltips and the creative tab
 * ({@link #client}).
 *
 * <p>A type is skipped (debug log) if a required mod is missing, and with a warning if its handler
 * or a recipe type is unknown. The config's allow and deny lists apply too; as the config may load
 * after the first datapack load, {@link #refresh} applies them again when the server starts.
 * Servers of a type that is gone show "Unknown type" and do nothing; they are never deleted.
 */
public final class ServerTypes {

    private static final Logger LOGGER = LogUtils.getLogger();
    /** Datapack folder: {@code data/<namespace>/rackmount/server_type/}. */
    public static final String DIRECTORY = "rackmount/server_type";

    private static volatile Map<ResourceLocation, ServerType> loaded = Map.of();
    private static volatile Map<ResourceLocation, ServerType> index = Map.of();
    private static volatile Map<ResourceLocation, ServerType> client = Map.of();
    /** GameTest runs only: types no datapack ships (kept across reloads). */
    private static final Map<ResourceLocation, ServerType> TEST_TYPES = new java.util.concurrent.ConcurrentHashMap<>();
    /** Increases with every change of {@link #index}; networks re-check their racks when it does. */
    private static volatile int version;

    private ServerTypes() {
    }

    /** Server: the type with this id, if it is loaded. */
    public static Optional<ServerType> get(ResourceLocation id) {
        return id == null ? Optional.empty() : Optional.ofNullable(index.get(id));
    }

    /** Server: every loaded type, sorted by id. */
    public static Map<ResourceLocation, ServerType> all() {
        return index;
    }

    public static int version() {
        return version;
    }

    /** Client: the copy the server sent (sorted by id). */
    public static Map<ResourceLocation, ServerType> client() {
        return client;
    }

    public static void setClient(Map<ResourceLocation, ServerType> types) {
        client = Map.copyOf(new TreeMap<>(types));
    }

    /**
     * GameTest runs only (system property {@code rackmount.gametest}): adds a type no datapack ships,
     * for machines that exist only in tests. Refused on a normal server.
     */
    public static void addForTests(ResourceLocation id, ServerType type) {
        if (!Boolean.getBoolean("rackmount.gametest")) {
            throw new IllegalStateException("test server types are only for GameTest runs");
        }
        if (!type.equals(TEST_TYPES.put(id, type))) {
            refresh();
        }
    }

    /** Applies the config's allow and deny lists to what the datapacks gave. */
    public static void refresh() {
        Map<ResourceLocation, ServerType> filtered = new TreeMap<>();
        boolean config = RackmountConfig.SPEC.isLoaded();
        var allow = config ? RackmountConfig.SERVER_TYPE_ALLOW.get() : java.util.List.<String>of();
        var deny = config ? RackmountConfig.SERVER_TYPE_DENY.get() : java.util.List.<String>of();
        loaded.forEach((id, type) -> {
            String name = id.toString();
            if ((!allow.isEmpty() && !allow.contains(name)) || deny.contains(name)) {
                LOGGER.debug("Server type {} disabled by config", id);
                return;
            }
            filtered.put(id, type);
        });
        filtered.putAll(TEST_TYPES);
        index = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(filtered));
        version++;
    }

    /** Server types in datapacks. */
    public static final class Loader extends SimpleJsonResourceReloadListener {

        private static final Gson GSON = new GsonBuilder().create();

        public Loader() {
            super(GSON, DIRECTORY);
        }

        @Override
        protected void apply(Map<ResourceLocation, JsonElement> files, ResourceManager resources, ProfilerFiller profiler) {
            Map<ResourceLocation, ServerType> types = new HashMap<>();
            files.forEach((id, json) -> ServerType.CODEC.parse(JsonOps.INSTANCE, json)
                    .resultOrPartial(error -> LOGGER.warn("Bad server type {}: {}", id, error))
                    .filter(type -> usable(id, type))
                    .ifPresent(type -> types.put(id, type)));
            loaded = Map.copyOf(types);
            refresh();
            LOGGER.info("Loaded {} Rackmount server types", index.size());
        }

        private static boolean usable(ResourceLocation id, ServerType type) {
            for (String mod : type.requiredMods()) {
                if (!ModList.get().isLoaded(mod)) {
                    LOGGER.debug("Server type {} skipped: mod {} is not installed", id, mod);
                    return false;
                }
            }
            if (MachineHandlers.get(type.handler()).isEmpty()) {
                LOGGER.warn("Server type {} skipped: unknown handler {}", id, type.handler());
                return false;
            }
            if (!MachineHandlers.timingOk(type)) {
                LOGGER.warn("Server type {} skipped: handler {} has no recipe time; give ticks_per_operation a number",
                        id, type.handler());
                return false;
            }
            for (ResourceLocation recipeType : type.recipeTypes()) {
                if (!BuiltInRegistries.RECIPE_TYPE.containsKey(recipeType)) {
                    LOGGER.warn("Server type {} skipped: unknown recipe type {}", id, recipeType);
                    return false;
                }
            }
            if (!BuiltInRegistries.ITEM.containsKey(type.machineItem())) {
                LOGGER.warn("Server type {} skipped: unknown machine item {}", id, type.machineItem());
                return false;
            }
            return true;
        }
    }
}
