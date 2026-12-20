package dev.rackmount.storage;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.Objects;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * An item type in storage: item plus component patch, without a count (DESIGN.md §8.1).
 * Immutable, with a cached hash.
 */
public final class ItemKey {

    public static final Codec<ItemKey> CODEC = RecordCodecBuilder.create(i -> i.group(
            BuiltInRegistries.ITEM.byNameCodec().fieldOf("id").forGetter(ItemKey::item),
            DataComponentPatch.CODEC.optionalFieldOf("components", DataComponentPatch.EMPTY).forGetter(ItemKey::components)
    ).apply(i, ItemKey::new));

    /** For terminal packets. Decoding air fails, which drops the packet's connection. */
    public static final StreamCodec<RegistryFriendlyByteBuf, ItemKey> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.holderRegistry(Registries.ITEM), k -> BuiltInRegistries.ITEM.wrapAsHolder(k.item()),
            DataComponentPatch.STREAM_CODEC, ItemKey::components,
            (item, components) -> new ItemKey(item.value(), components));

    private final Item item;
    private final DataComponentPatch components;
    private final int hash;

    public ItemKey(Item item, DataComponentPatch components) {
        this.item = Objects.requireNonNull(item, "item");
        this.components = Objects.requireNonNull(components, "components");
        if (item == Items.AIR) {
            throw new IllegalArgumentException("air is not storable");
        }
        this.hash = 31 * item.hashCode() + components.hashCode();
    }

    public static ItemKey of(ItemStack stack) {
        return new ItemKey(stack.getItem(), stack.getComponentsPatch());
    }

    public Item item() {
        return item;
    }

    public DataComponentPatch components() {
        return components;
    }

    public ItemStack toStack(int count) {
        return new ItemStack(BuiltInRegistries.ITEM.wrapAsHolder(item), count, components);
    }

    @Override
    public boolean equals(Object o) {
        return this == o || (o instanceof ItemKey k && hash == k.hash && item == k.item && components.equals(k.components));
    }

    @Override
    public int hashCode() {
        return hash;
    }

    @Override
    public String toString() {
        return BuiltInRegistries.ITEM.getKey(item) + (components.isEmpty() ? "" : components.toString());
    }
}
