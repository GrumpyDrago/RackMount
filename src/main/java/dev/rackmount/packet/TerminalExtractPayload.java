package dev.rackmount.packet;

import dev.rackmount.Rackmount;
import dev.rackmount.storage.ItemKey;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * Client → server: take {@code amount} of {@code key} out of the network through an open Terminal,
 * onto the cursor or (with {@code toInventory}) into the inventory. The server clamps the amount
 * to one stack.
 */
public record TerminalExtractPayload(int containerId, ItemKey key, int amount, boolean toInventory)
        implements CustomPacketPayload {

    public static final Type<TerminalExtractPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(Rackmount.MOD_ID, "terminal_extract"));

    public static final StreamCodec<RegistryFriendlyByteBuf, TerminalExtractPayload> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, TerminalExtractPayload::containerId,
            ItemKey.STREAM_CODEC, TerminalExtractPayload::key,
            ByteBufCodecs.VAR_INT, TerminalExtractPayload::amount,
            ByteBufCodecs.BOOL, TerminalExtractPayload::toInventory,
            TerminalExtractPayload::new);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
