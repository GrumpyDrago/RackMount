package dev.rackmount.packet;

import dev.rackmount.Rackmount;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * Client → server: one edit in the Controller screen. {@code a} and {@code b} are rack positions
 * ({@code BlockPos.asLong()}) where the action needs them; {@code text} is a name.
 */
public record GroupEditPayload(int containerId, Action action, int group, long a, long b, String text)
        implements CustomPacketPayload {

    public enum Action {
        CREATE_PARALLEL,
        CREATE_CHAIN,
        DELETE,
        RENAME,
        CYCLE_COLOR,
        TOGGLE_MODE,
        ADD_MEMBER,
        REMOVE_MEMBER,
        ADD_EDGE,
        REMOVE_EDGE,
        /** The edge's filter becomes the item on the cursor (empty cursor: any item). */
        SET_FILTER
    }

    public static final Type<GroupEditPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(Rackmount.MOD_ID, "group_edit"));

    private static final StreamCodec<RegistryFriendlyByteBuf, Action> ACTION =
            ByteBufCodecs.VAR_INT.map(i -> Action.values()[Math.floorMod(i, Action.values().length)], Action::ordinal)
                    .mapStream(b -> b);

    public static final StreamCodec<RegistryFriendlyByteBuf, GroupEditPayload> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, GroupEditPayload::containerId,
            ACTION, GroupEditPayload::action,
            ByteBufCodecs.VAR_INT, GroupEditPayload::group,
            ByteBufCodecs.VAR_LONG, GroupEditPayload::a,
            ByteBufCodecs.VAR_LONG, GroupEditPayload::b,
            ByteBufCodecs.stringUtf8(64), GroupEditPayload::text,
            GroupEditPayload::new);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
