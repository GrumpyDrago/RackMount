package dev.rackmount.storage;

import com.mojang.serialization.Codec;
import java.util.List;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;

/**
 * A kind of storage server contents (DESIGN.md §3.2, §8.1): items or fluids. Each kind has its own
 * key type and its own storage in a network.
 *
 * @param <K> key type
 */
public final class StorageKind<K> {

    public static final StorageKind<ItemKey> ITEM = new StorageKind<>("item", ItemKey.CODEC, ItemKey.STREAM_CODEC);
    public static final StorageKind<FluidKey> FLUID = new StorageKind<>("fluid", FluidKey.CODEC, FluidKey.STREAM_CODEC);
    private static final List<StorageKind<?>> ALL = List.of(ITEM, FLUID);

    private final String name;
    private final Codec<K> codec;
    private final StreamCodec<RegistryFriendlyByteBuf, K> streamCodec;

    private StorageKind(String name, Codec<K> codec, StreamCodec<RegistryFriendlyByteBuf, K> streamCodec) {
        this.name = name;
        this.codec = codec;
        this.streamCodec = streamCodec;
    }

    /** Saved name ("item", "fluid"). */
    public String name() {
        return name;
    }

    public Codec<K> codec() {
        return codec;
    }

    public StreamCodec<RegistryFriendlyByteBuf, K> streamCodec() {
        return streamCodec;
    }

    /** The kind saved as {@code name}, or null. */
    public static StorageKind<?> byName(String name) {
        for (StorageKind<?> kind : ALL) {
            if (kind.name.equals(name)) {
                return kind;
            }
        }
        return null;
    }

    @Override
    public String toString() {
        return name;
    }
}
