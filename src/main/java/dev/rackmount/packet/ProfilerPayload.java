package dev.rackmount.packet;

import dev.rackmount.Rackmount;
import dev.rackmount.world.NetworkAdmin;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * Server → client: the profiler's numbers (DESIGN.md §16.5). {@code open} asks the client to open
 * the profiler screen; otherwise an open one is refreshed.
 *
 * @param mainMean Rackmount's main-thread time per tick (ns), mean over the last ticks
 * @param mainPeak the same, longest tick
 */
public record ProfilerPayload(boolean open, long mainMean, long mainPeak, int threads, int queued, List<Row> rows)
        implements CustomPacketPayload {

    /** Most networks sent (the busiest first). */
    public static final int MAX_ROWS = 512;

    /** One network. Times in ns. */
    public record Row(long id, ResourceLocation dimension, BlockPos pos, String status, int size, int racks,
                      long portsUsed, long portsCapacity, long cost, boolean online, long mainMean, long mainPeak,
                      long netMean, long netPeak, long ticksDropped, String thread) {

        public static Row of(NetworkAdmin.Summary s) {
            return new Row(s.id(), s.dimension().location(), s.controller() != null ? s.controller() : s.origin(),
                    s.status().name(), s.size(), s.racks(), s.portsUsed(), s.portsCapacity(), s.cost(), s.online(),
                    s.mainMeanNanos(), s.mainPeakNanos(), s.ticks().meanNanos(), s.ticks().peakNanos(),
                    s.ticks().ticksDropped(), s.thread());
        }

        private void write(FriendlyByteBuf buf) {
            buf.writeVarLong(id);
            buf.writeResourceLocation(dimension);
            buf.writeBlockPos(pos);
            buf.writeUtf(status, 32);
            buf.writeVarInt(size);
            buf.writeVarInt(racks);
            buf.writeVarLong(portsUsed);
            buf.writeVarLong(portsCapacity);
            buf.writeVarLong(cost);
            buf.writeBoolean(online);
            buf.writeVarLong(mainMean);
            buf.writeVarLong(mainPeak);
            buf.writeVarLong(netMean);
            buf.writeVarLong(netPeak);
            buf.writeVarLong(ticksDropped);
            buf.writeUtf(thread, 64);
        }

        private static Row read(FriendlyByteBuf buf) {
            return new Row(buf.readVarLong(), buf.readResourceLocation(), buf.readBlockPos(), buf.readUtf(32),
                    buf.readVarInt(), buf.readVarInt(), buf.readVarLong(), buf.readVarLong(), buf.readVarLong(),
                    buf.readBoolean(), buf.readVarLong(), buf.readVarLong(), buf.readVarLong(), buf.readVarLong(),
                    buf.readVarLong(), buf.readUtf(64));
        }
    }

    public static final Type<ProfilerPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(Rackmount.MOD_ID, "profiler"));

    public static final StreamCodec<RegistryFriendlyByteBuf, ProfilerPayload> STREAM_CODEC = StreamCodec.of(
            (buf, p) -> {
                buf.writeBoolean(p.open);
                buf.writeVarLong(p.mainMean);
                buf.writeVarLong(p.mainPeak);
                buf.writeVarInt(p.threads);
                buf.writeVarInt(p.queued);
                buf.writeVarInt(p.rows.size());
                p.rows.forEach(r -> r.write(buf));
            },
            buf -> {
                boolean open = buf.readBoolean();
                long mean = buf.readVarLong();
                long peak = buf.readVarLong();
                int threads = buf.readVarInt();
                int queued = buf.readVarInt();
                int n = Math.min(buf.readVarInt(), MAX_ROWS);
                List<Row> rows = new ArrayList<>(n);
                for (int i = 0; i < n; i++) {
                    rows.add(Row.read(buf));
                }
                return new ProfilerPayload(open, mean, peak, threads, queued, rows);
            });

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /** Client → server: the profiler screen was closed; stop sending. */
    public record Closed() implements CustomPacketPayload {
        public static final Type<Closed> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(Rackmount.MOD_ID, "profiler_closed"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Closed> STREAM_CODEC = StreamCodec.unit(new Closed());

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }
}
