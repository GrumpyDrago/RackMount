package dev.rackmount.packet;

import dev.rackmount.Rackmount;
import java.util.List;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

/**
 * Server → client: what the Controller screen shows (DESIGN.md §7.5): a network summary, its machine
 * groups and the Machine Racks in no group. Positions are {@code BlockPos.asLong()}.
 */
public record GroupsPayload(int containerId, List<Component> summary, List<Group> groups, List<Rack> ungrouped)
        implements CustomPacketPayload {

    public static final Type<GroupsPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(Rackmount.MOD_ID, "groups"));

    /** A Machine Rack: where it is and the machine it runs (empty: no or unknown server). */
    public record Rack(long pos, ItemStack icon) {
        static final StreamCodec<RegistryFriendlyByteBuf, Rack> STREAM_CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_LONG, Rack::pos,
                ItemStack.OPTIONAL_STREAM_CODEC, Rack::icon,
                Rack::new);
    }

    /** An edge of a Chain; {@code filter} empty = any item. */
    public record Edge(long from, long to, ItemStack filter) {
        static final StreamCodec<RegistryFriendlyByteBuf, Edge> STREAM_CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_LONG, Edge::from,
                ByteBufCodecs.VAR_LONG, Edge::to,
                ItemStack.OPTIONAL_STREAM_CODEC, Edge::filter,
                Edge::new);
    }

    /** {@code mode}: 0 Parallel, 1 Chain. {@code problem}: a translation key, or empty if valid. */
    public record Group(int id, String name, int color, int mode, List<Rack> members, List<Edge> edges, String problem) {
        static final StreamCodec<RegistryFriendlyByteBuf, Group> STREAM_CODEC = new StreamCodec<>() {
            @Override
            public Group decode(RegistryFriendlyByteBuf buf) {
                return new Group(buf.readVarInt(), buf.readUtf(64), buf.readInt(), buf.readVarInt(),
                        Rack.STREAM_CODEC.apply(ByteBufCodecs.list(1024)).decode(buf),
                        Edge.STREAM_CODEC.apply(ByteBufCodecs.list(4096)).decode(buf),
                        buf.readUtf(128));
            }

            @Override
            public void encode(RegistryFriendlyByteBuf buf, Group g) {
                buf.writeVarInt(g.id());
                buf.writeUtf(g.name(), 64);
                buf.writeInt(g.color());
                buf.writeVarInt(g.mode());
                Rack.STREAM_CODEC.apply(ByteBufCodecs.list(1024)).encode(buf, g.members());
                Edge.STREAM_CODEC.apply(ByteBufCodecs.list(4096)).encode(buf, g.edges());
                buf.writeUtf(g.problem(), 128);
            }
        };
    }

    public static final StreamCodec<RegistryFriendlyByteBuf, GroupsPayload> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, GroupsPayload::containerId,
            ComponentSerialization.STREAM_CODEC.apply(ByteBufCodecs.list(16)), GroupsPayload::summary,
            Group.STREAM_CODEC.apply(ByteBufCodecs.list(1024)), GroupsPayload::groups,
            Rack.STREAM_CODEC.apply(ByteBufCodecs.list(4096)), GroupsPayload::ungrouped,
            GroupsPayload::new);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
