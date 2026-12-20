package dev.rackmount.storage;

import com.mojang.serialization.Codec;
import java.util.Objects;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.ResourceLocation;

/**
 * A chemical type in storage (DESIGN.md §8.1, §12): the chemical's registry id, without an amount.
 * Amounts are in mB. Mekanism 10.7 chemicals carry no extra data, so the id is the whole key; it
 * needs no Mekanism class, so storage, transactions and saving work the same with or without
 * Mekanism. Only {@link ChemicalBridge} turns keys into Mekanism chemicals.
 */
public record ChemicalKey(ResourceLocation id) {

    public static final Codec<ChemicalKey> CODEC = ResourceLocation.CODEC.xmap(ChemicalKey::new, ChemicalKey::id);

    public static final StreamCodec<RegistryFriendlyByteBuf, ChemicalKey> STREAM_CODEC =
            ResourceLocation.STREAM_CODEC.<RegistryFriendlyByteBuf>cast().map(ChemicalKey::new, ChemicalKey::id);

    public ChemicalKey {
        Objects.requireNonNull(id, "id");
    }

    public static ChemicalKey of(String id) {
        return new ChemicalKey(ResourceLocation.parse(id));
    }

    @Override
    public String toString() {
        return id.toString();
    }
}
