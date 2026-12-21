package dev.rackmount.packet;

import dev.rackmount.Rackmount;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

/**
 * Client → server: an ingredient dragged from a recipe viewer onto a ghost slot (a pattern
 * encoder input or an Interface Adapter export filter). Sets a copy; no item moves.
 */
public record GhostSlotPayload(int containerId, int slot, ItemStack stack) implements CustomPacketPayload {

    public static final Type<GhostSlotPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(Rackmount.MOD_ID, "ghost_slot"));

    public static final StreamCodec<RegistryFriendlyByteBuf, GhostSlotPayload> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, GhostSlotPayload::containerId,
            ByteBufCodecs.VAR_INT, GhostSlotPayload::slot,
            ItemStack.OPTIONAL_STREAM_CODEC, GhostSlotPayload::stack,
            GhostSlotPayload::new);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
