package dev.rackmount.data;

import com.mojang.datafixers.util.Either;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.netty.buffer.ByteBuf;
import java.util.List;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;

/**
 * A Machine Server type (DESIGN.md §7.2), loaded from
 * {@code data/<namespace>/rackmount/server_type/<name>.json}. Immutable.
 *
 * @param requiredMods     the type is skipped if any is missing
 * @param machineItem      the real machine (tooltip, later the crafting recipe)
 * @param recipeTypes      recipe types it runs
 * @param handler          code adapter for those recipes (§7.3)
 * @param ticksPerOperation ticks per operation, or {@link #RECIPE_TIME} to use the recipe's own
 * @param energyPerTick    extra draw while running
 * @param idleEnergyPerTick draw while powered
 * @param tier             progression gate (§13)
 */
public record ServerType(List<String> requiredMods, ResourceLocation machineItem, List<ResourceLocation> recipeTypes,
                         ResourceLocation handler, int ticksPerOperation, long energyPerTick, long idleEnergyPerTick,
                         int tier) {

    /** {@code "ticks_per_operation": "recipe"}. */
    public static final int RECIPE_TIME = -1;

    private static final Codec<Integer> TICKS = Codec.either(Codec.intRange(1, 1_000_000), Codec.STRING).comapFlatMap(
            either -> either.map(DataResult::success,
                    s -> "recipe".equals(s) ? DataResult.success(RECIPE_TIME)
                            : DataResult.error(() -> "ticks_per_operation must be a number or 'recipe': " + s)),
            ticks -> ticks == RECIPE_TIME ? Either.right("recipe") : Either.left(ticks));

    public static final Codec<ServerType> CODEC = RecordCodecBuilder.create(i -> i.group(
            Codec.STRING.listOf().optionalFieldOf("required_mods", List.of()).forGetter(ServerType::requiredMods),
            ResourceLocation.CODEC.fieldOf("machine_item").forGetter(ServerType::machineItem),
            ResourceLocation.CODEC.listOf().fieldOf("recipe_types").forGetter(ServerType::recipeTypes),
            ResourceLocation.CODEC.fieldOf("handler").forGetter(ServerType::handler),
            TICKS.fieldOf("ticks_per_operation").forGetter(ServerType::ticksPerOperation),
            Codec.LONG.fieldOf("energy_per_tick").forGetter(ServerType::energyPerTick),
            Codec.LONG.fieldOf("idle_energy_per_tick").forGetter(ServerType::idleEnergyPerTick),
            Codec.intRange(1, 4).optionalFieldOf("tier", 1).forGetter(ServerType::tier)
    ).apply(i, ServerType::new));

    /** What a client needs (tooltips, the creative tab). */
    public static final StreamCodec<ByteBuf, ServerType> STREAM_CODEC = new StreamCodec<>() {
        @Override
        public ServerType decode(ByteBuf buf) {
            ResourceLocation item = ResourceLocation.STREAM_CODEC.decode(buf);
            int ticks = ByteBufCodecs.VAR_INT.decode(buf);
            long energy = ByteBufCodecs.VAR_LONG.decode(buf);
            long idle = ByteBufCodecs.VAR_LONG.decode(buf);
            int tier = ByteBufCodecs.VAR_INT.decode(buf);
            ResourceLocation handler = ResourceLocation.STREAM_CODEC.decode(buf);
            return new ServerType(List.of(), item, List.of(), handler, ticks, energy, idle, tier);
        }

        @Override
        public void encode(ByteBuf buf, ServerType type) {
            ResourceLocation.STREAM_CODEC.encode(buf, type.machineItem());
            ByteBufCodecs.VAR_INT.encode(buf, type.ticksPerOperation());
            ByteBufCodecs.VAR_LONG.encode(buf, type.energyPerTick());
            ByteBufCodecs.VAR_LONG.encode(buf, type.idleEnergyPerTick());
            ByteBufCodecs.VAR_INT.encode(buf, type.tier());
            ResourceLocation.STREAM_CODEC.encode(buf, type.handler());
        }
    };

    public ServerType {
        requiredMods = List.copyOf(requiredMods);
        recipeTypes = List.copyOf(recipeTypes);
        if (energyPerTick < 0 || idleEnergyPerTick < 0) {
            throw new IllegalArgumentException("energy must be >= 0");
        }
    }

    public Item item() {
        return BuiltInRegistries.ITEM.get(machineItem);
    }

    /**
     * Whether a rack of this type can run the patterns of {@code other}: same handler and every
     * recipe type of {@code other} (a Mekanism factory for its plain machine, DESIGN.md §7.8).
     */
    public boolean standsInFor(ServerType other) {
        return handler.equals(other.handler) && !other.recipeTypes.isEmpty() && recipeTypes.containsAll(other.recipeTypes);
    }

    /**
     * What the members of a Parallel group must share (DESIGN.md §7.5): types that stand in for each
     * other (same handler and recipe types, such as a Mekanism factory and its plain machine) share
     * it; any other type only with itself. Null for no type.
     */
    public static Object parallelKey(ResourceLocation id) {
        if (id == null) {
            return null;
        }
        return ServerTypes.get(id).filter(t -> !t.recipeTypes().isEmpty())
                .<Object>map(t -> List.of(t.handler(), java.util.Set.copyOf(t.recipeTypes()))).orElse(id);
    }
}
