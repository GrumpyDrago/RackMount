package dev.rackmount.packet;

import dev.rackmount.Rackmount;
import dev.rackmount.storage.ChemicalKey;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** Client → server: fill the chemical tank item on the cursor with {@code key} from the network. */
public record TerminalFillChemicalPayload(int containerId, ChemicalKey key) implements CustomPacketPayload {

    public static final Type<TerminalFillChemicalPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(Rackmount.MOD_ID, "terminal_fill_chemical"));

    public static final StreamCodec<RegistryFriendlyByteBuf, TerminalFillChemicalPayload> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, TerminalFillChemicalPayload::containerId,
            ChemicalKey.STREAM_CODEC, TerminalFillChemicalPayload::key,
            TerminalFillChemicalPayload::new);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
