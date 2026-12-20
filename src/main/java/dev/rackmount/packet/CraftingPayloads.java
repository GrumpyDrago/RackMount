package dev.rackmount.packet;

import dev.rackmount.Rackmount;
import dev.rackmount.storage.ItemKey;
import java.util.List;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * Autocrafting packets of an open Terminal (DESIGN.md §9.3). Every server-bound packet names the
 * Terminal's container id; the server checks the Craft permission (§10).
 */
public final class CraftingPayloads {

    private CraftingPayloads() {
    }

    private static <T extends CustomPacketPayload> CustomPacketPayload.Type<T> payloadType(String name) {
        return new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath(Rackmount.MOD_ID, name));
    }

    /** Server → client: every item the network can craft (replaces the list). */
    public record Craftables(int containerId, List<ItemKey> keys) implements CustomPacketPayload {
        public static final Type<Craftables> TYPE = payloadType("craftables");
        public static final StreamCodec<RegistryFriendlyByteBuf, Craftables> STREAM_CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_INT, Craftables::containerId,
                ItemKey.STREAM_CODEC.apply(ByteBufCodecs.list()), Craftables::keys,
                Craftables::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** Client → server: plan crafting {@code amount} of {@code key}. */
    public record Request(int containerId, ItemKey key, int amount) implements CustomPacketPayload {
        public static final Type<Request> TYPE = payloadType("craft_request");
        public static final StreamCodec<RegistryFriendlyByteBuf, Request> STREAM_CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_INT, Request::containerId,
                ItemKey.STREAM_CODEC, Request::key,
                ByteBufCodecs.VAR_INT, Request::amount,
                Request::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** One line of a preview: taken from storage, crafted, missing. */
    public record Row(ItemKey key, long fromStorage, long crafted, long missing) {
        public static final StreamCodec<RegistryFriendlyByteBuf, Row> STREAM_CODEC = StreamCodec.composite(
                ItemKey.STREAM_CODEC, Row::key,
                ByteBufCodecs.VAR_LONG, Row::fromStorage,
                ByteBufCodecs.VAR_LONG, Row::crafted,
                ByteBufCodecs.VAR_LONG, Row::missing,
                Row::new);
    }

    /**
     * Server → client: the plan for request {@code id}. {@code status} is a
     * {@code CraftPlan.Status} ordinal; {@code compute}: a Compute Rack can take the job now;
     * {@code missingTargets}: {@code type:<id>} or {@code handler:<id>} of machines the network lacks.
     */
    public record Preview(int containerId, int id, ItemKey target, long amount, int status, boolean compute, long jobSize,
                          List<Row> rows, List<String> missingTargets) implements CustomPacketPayload {
        public static final Type<Preview> TYPE = payloadType("craft_preview");
        public static final StreamCodec<RegistryFriendlyByteBuf, Preview> STREAM_CODEC = StreamCodec.of(Preview::write, Preview::read);

        private static void write(RegistryFriendlyByteBuf buf, Preview p) {
            buf.writeVarInt(p.containerId);
            buf.writeVarInt(p.id);
            ItemKey.STREAM_CODEC.encode(buf, p.target);
            buf.writeVarLong(p.amount);
            buf.writeVarInt(p.status);
            buf.writeBoolean(p.compute);
            buf.writeVarLong(p.jobSize);
            Row.STREAM_CODEC.apply(ByteBufCodecs.list()).encode(buf, p.rows);
            ByteBufCodecs.STRING_UTF8.apply(ByteBufCodecs.list()).encode(buf, p.missingTargets);
        }

        private static Preview read(RegistryFriendlyByteBuf buf) {
            return new Preview(buf.readVarInt(), buf.readVarInt(), ItemKey.STREAM_CODEC.decode(buf), buf.readVarLong(),
                    buf.readVarInt(), buf.readBoolean(), buf.readVarLong(),
                    Row.STREAM_CODEC.apply(ByteBufCodecs.list()).decode(buf),
                    ByteBufCodecs.STRING_UTF8.apply(ByteBufCodecs.list()).decode(buf));
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** Client → server: start the job of preview {@code id}. */
    public record Start(int containerId, int id) implements CustomPacketPayload {
        public static final Type<Start> TYPE = payloadType("craft_start");
        public static final StreamCodec<RegistryFriendlyByteBuf, Start> STREAM_CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_INT, Start::containerId,
                ByteBufCodecs.VAR_INT, Start::id,
                Start::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** One job in the list. {@code status} is a {@code CraftingWork.Status} ordinal. */
    public record Job(long id, ItemKey target, long amount, long done, long total, int status, String requester) {
        public static final StreamCodec<RegistryFriendlyByteBuf, Job> STREAM_CODEC = StreamCodec.of((buf, j) -> {
            buf.writeVarLong(j.id);
            ItemKey.STREAM_CODEC.encode(buf, j.target);
            buf.writeVarLong(j.amount);
            buf.writeVarLong(j.done);
            buf.writeVarLong(j.total);
            buf.writeVarInt(j.status);
            buf.writeUtf(j.requester, 64);
        }, buf -> new Job(buf.readVarLong(), ItemKey.STREAM_CODEC.decode(buf), buf.readVarLong(), buf.readVarLong(),
                buf.readVarLong(), buf.readVarInt(), buf.readUtf(64)));
    }

    /** Server → client: the network's jobs (replaces the list). */
    public record Jobs(int containerId, List<Job> jobs) implements CustomPacketPayload {
        public static final Type<Jobs> TYPE = payloadType("craft_jobs");
        public static final StreamCodec<RegistryFriendlyByteBuf, Jobs> STREAM_CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_INT, Jobs::containerId,
                Job.STREAM_CODEC.apply(ByteBufCodecs.list()), Jobs::jobs,
                Jobs::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** Client → server: cancel job {@code id}. */
    public record Cancel(int containerId, long id) implements CustomPacketPayload {
        public static final Type<Cancel> TYPE = payloadType("craft_cancel");
        public static final StreamCodec<RegistryFriendlyByteBuf, Cancel> STREAM_CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_INT, Cancel::containerId,
                ByteBufCodecs.VAR_LONG, Cancel::id,
                Cancel::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }
}
