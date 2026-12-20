package dev.rackmount.packet;

import dev.rackmount.Rackmount;
import dev.rackmount.storage.FluidKey;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** Client → server: fill the container on the cursor with {@code key} from the network. */
public record TerminalFillPayload(int containerId, FluidKey key) implements CustomPacketPayload {

    public static final Type<TerminalFillPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(Rackmount.MOD_ID, "terminal_fill"));

    public static final StreamCodec<RegistryFriendlyByteBuf, TerminalFillPayload> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, TerminalFillPayload::containerId,
            FluidKey.STREAM_CODEC, TerminalFillPayload::key,
            TerminalFillPayload::new);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
