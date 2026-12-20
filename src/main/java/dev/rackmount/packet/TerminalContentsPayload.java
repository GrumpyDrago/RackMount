package dev.rackmount.packet;

import dev.rackmount.Rackmount;
import dev.rackmount.storage.ChemicalKey;
import dev.rackmount.storage.FluidKey;
import dev.rackmount.storage.ItemKey;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * Server → client: Terminal contents (DESIGN.md §14.4). With {@code reset} the terminal clears its
 * list first (a full list, possibly followed by more parts without reset); otherwise each entry is
 * the new amount of that key, 0 meaning gone.
 */
public record TerminalContentsPayload(int containerId, boolean reset, List<Map.Entry<ItemKey, Long>> items,
                                      List<Map.Entry<FluidKey, Long>> fluids,
                                      List<Map.Entry<ChemicalKey, Long>> chemicals) implements CustomPacketPayload {

    public static final Type<TerminalContentsPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(Rackmount.MOD_ID, "terminal_contents"));

    public static final StreamCodec<RegistryFriendlyByteBuf, TerminalContentsPayload> STREAM_CODEC =
            StreamCodec.of(TerminalContentsPayload::write, TerminalContentsPayload::read);

    private static void write(RegistryFriendlyByteBuf buf, TerminalContentsPayload p) {
        buf.writeVarInt(p.containerId);
        buf.writeBoolean(p.reset);
        buf.writeVarInt(p.items.size());
        for (Map.Entry<ItemKey, Long> e : p.items) {
            ItemKey.STREAM_CODEC.encode(buf, e.getKey());
            buf.writeVarLong(e.getValue());
        }
        buf.writeVarInt(p.fluids.size());
        for (Map.Entry<FluidKey, Long> e : p.fluids) {
            FluidKey.STREAM_CODEC.encode(buf, e.getKey());
            buf.writeVarLong(e.getValue());
        }
        buf.writeVarInt(p.chemicals.size());
        for (Map.Entry<ChemicalKey, Long> e : p.chemicals) {
            ChemicalKey.STREAM_CODEC.encode(buf, e.getKey());
            buf.writeVarLong(e.getValue());
        }
    }

    private static TerminalContentsPayload read(RegistryFriendlyByteBuf buf) {
        int containerId = buf.readVarInt();
        boolean reset = buf.readBoolean();
        int itemCount = buf.readVarInt();
        List<Map.Entry<ItemKey, Long>> items = new ArrayList<>(Math.min(itemCount, 4096));
        for (int i = 0; i < itemCount; i++) {
            items.add(Map.entry(ItemKey.STREAM_CODEC.decode(buf), buf.readVarLong()));
        }
        int fluidCount = buf.readVarInt();
        List<Map.Entry<FluidKey, Long>> fluids = new ArrayList<>(Math.min(fluidCount, 4096));
        for (int i = 0; i < fluidCount; i++) {
            fluids.add(Map.entry(FluidKey.STREAM_CODEC.decode(buf), buf.readVarLong()));
        }
        int chemicalCount = buf.readVarInt();
        List<Map.Entry<ChemicalKey, Long>> chemicals = new ArrayList<>(Math.min(chemicalCount, 4096));
        for (int i = 0; i < chemicalCount; i++) {
            chemicals.add(Map.entry(ChemicalKey.STREAM_CODEC.decode(buf), buf.readVarLong()));
        }
        return new TerminalContentsPayload(containerId, reset, items, fluids, chemicals);
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
