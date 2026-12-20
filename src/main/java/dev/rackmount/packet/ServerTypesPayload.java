package dev.rackmount.packet;

import dev.rackmount.Rackmount;
import dev.rackmount.data.ServerType;
import java.util.Map;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** Server → client: the loaded server types, for tooltips and the creative tab (DESIGN.md §7.2). */
public record ServerTypesPayload(Map<ResourceLocation, ServerType> types) implements CustomPacketPayload {

    public static final Type<ServerTypesPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(Rackmount.MOD_ID, "server_types"));

    public static final StreamCodec<RegistryFriendlyByteBuf, ServerTypesPayload> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.<RegistryFriendlyByteBuf, ResourceLocation, ServerType, Map<ResourceLocation, ServerType>>map(
                    java.util.HashMap::new, ResourceLocation.STREAM_CODEC.cast(), ServerType.STREAM_CODEC.cast(), 4096),
            ServerTypesPayload::types,
            ServerTypesPayload::new);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
