package dev.rackmount.packet;

import dev.rackmount.Rackmount;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * Client → server: the settings of one Interface Adapter export slot (its filter is set by clicking
 * the slot with an item). {@code amount} is items or mB.
 */
public record InterfaceStockPayload(int containerId, int slot, int amount, boolean pushAll, boolean fluid)
        implements CustomPacketPayload {

    public static final Type<InterfaceStockPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(Rackmount.MOD_ID, "interface_stock"));

    public static final StreamCodec<ByteBuf, InterfaceStockPayload> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, InterfaceStockPayload::containerId,
            ByteBufCodecs.VAR_INT, InterfaceStockPayload::slot,
            ByteBufCodecs.VAR_INT, InterfaceStockPayload::amount,
            ByteBufCodecs.BOOL, InterfaceStockPayload::pushAll,
            ByteBufCodecs.BOOL, InterfaceStockPayload::fluid,
            InterfaceStockPayload::new);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
