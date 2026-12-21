package dev.rackmount.packet;

import dev.rackmount.Rackmount;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * Client → server: the Open Wireless Terminal key was pressed. The server picks the terminal
 * ({@link dev.rackmount.content.item.WirelessTerminalItem#find}) and checks range and permissions as
 * for a right-click; the client sends nothing else.
 */
public record OpenWirelessPayload() implements CustomPacketPayload {
    public static final Type<OpenWirelessPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(Rackmount.MOD_ID, "open_wireless"));
    public static final StreamCodec<ByteBuf, OpenWirelessPayload> STREAM_CODEC = StreamCodec.unit(new OpenWirelessPayload());

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
