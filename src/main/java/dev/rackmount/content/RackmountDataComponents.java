package dev.rackmount.content;

import dev.rackmount.Rackmount;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

/** Item data components. */
public final class RackmountDataComponents {

    public static final DeferredRegister.DataComponents COMPONENTS =
            DeferredRegister.createDataComponents(Registries.DATA_COMPONENT_TYPE, Rackmount.MOD_ID);

    /**
     * The id of a Storage Server's contents in the storage registry (DESIGN.md §8.2). The item holds
     * only this id, never the contents (CLAUDE.md rule 6).
     */
    public static final DeferredHolder<DataComponentType<?>, DataComponentType<UUID>> STORAGE_ID =
            COMPONENTS.registerComponentType("storage_id",
                    b -> b.persistent(UUIDUtil.CODEC).networkSynchronized(UUIDUtil.STREAM_CODEC));

    /**
     * A Machine Server's type (DESIGN.md §7.1): one item, many types. The id of a server type in
     * datapacks ({@code data/<namespace>/rackmount/server_type/<name>.json}).
     */
    public static final DeferredHolder<DataComponentType<?>, DataComponentType<ResourceLocation>> SERVER_TYPE =
            COMPONENTS.registerComponentType("server_type",
                    b -> b.persistent(ResourceLocation.CODEC).networkSynchronized(ResourceLocation.STREAM_CODEC));

    /** Network Tool: 0 = rack settings, 1 = link Machine Racks into groups. */
    public static final DeferredHolder<DataComponentType<?>, DataComponentType<Integer>> TOOL_MODE =
            COMPONENTS.registerComponentType("tool_mode",
                    b -> b.persistent(com.mojang.serialization.Codec.INT).networkSynchronized(
                            net.minecraft.network.codec.ByteBufCodecs.VAR_INT));

    /** Network Tool in link mode: the Machine Rack picked first. */
    public static final DeferredHolder<DataComponentType<?>, DataComponentType<net.minecraft.core.GlobalPos>> LINK_FROM =
            COMPONENTS.registerComponentType("link_from",
                    b -> b.persistent(net.minecraft.core.GlobalPos.CODEC).networkSynchronized(
                            net.minecraft.core.GlobalPos.STREAM_CODEC));

    /** Access Card: the player it is bound to (none: blank card). DESIGN.md §10. */
    public static final DeferredHolder<DataComponentType<?>, DataComponentType<dev.rackmount.security.CardHolder>> CARD_HOLDER =
            COMPONENTS.registerComponentType("card_holder",
                    b -> b.persistent(dev.rackmount.security.CardHolder.CODEC)
                            .networkSynchronized(dev.rackmount.security.CardHolder.STREAM_CODEC));

    /** Access Card: permission mask ({@code dev.rackmount.core.security.Permission#bit}). */
    /** The team a Team Access Card is bound to (Phase 21). */
    public static final DeferredHolder<DataComponentType<?>, DataComponentType<dev.rackmount.security.TeamRef>> CARD_TEAM =
            COMPONENTS.registerComponentType("card_team",
                    b -> b.persistent(dev.rackmount.security.TeamRef.CODEC)
                            .networkSynchronized(dev.rackmount.security.TeamRef.STREAM_CODEC));

    public static final DeferredHolder<DataComponentType<?>, DataComponentType<Integer>> CARD_PERMISSIONS =
            COMPONENTS.registerComponentType("card_permissions",
                    b -> b.persistent(com.mojang.serialization.Codec.INT).networkSynchronized(
                            net.minecraft.network.codec.ByteBufCodecs.VAR_INT));

    /** Wireless Terminal: the Controller of the network it is linked to. */
    public static final DeferredHolder<DataComponentType<?>, DataComponentType<net.minecraft.core.GlobalPos>> WIRELESS_LINK =
            COMPONENTS.registerComponentType("wireless_link",
                    b -> b.persistent(net.minecraft.core.GlobalPos.CODEC).networkSynchronized(
                            net.minecraft.core.GlobalPos.STREAM_CODEC));

    /** Encoded Pattern: the recipe it describes (DESIGN.md §9.1). No items, only their description. */
    public static final DeferredHolder<DataComponentType<?>, DataComponentType<dev.rackmount.crafting.EncodedPattern>> PATTERN =
            COMPONENTS.registerComponentType("pattern",
                    b -> b.persistent(dev.rackmount.crafting.EncodedPattern.CODEC)
                            .networkSynchronized(dev.rackmount.crafting.EncodedPattern.STREAM_CODEC));

    private RackmountDataComponents() {
    }
}
