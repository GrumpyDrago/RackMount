package dev.rackmount.storage;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.Objects;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.fluids.FluidStack;

/**
 * A fluid type in storage: fluid plus component patch, without an amount (DESIGN.md §8.1). Amounts
 * are in mB. Immutable, with a cached hash.
 */
public final class FluidKey {

    public static final Codec<FluidKey> CODEC = RecordCodecBuilder.create(i -> i.group(
            BuiltInRegistries.FLUID.byNameCodec().fieldOf("id").forGetter(FluidKey::fluid),
            DataComponentPatch.CODEC.optionalFieldOf("components", DataComponentPatch.EMPTY).forGetter(FluidKey::components)
    ).apply(i, FluidKey::new));

    /** For terminal packets. Decoding the empty fluid fails, which drops the packet's connection. */
    public static final StreamCodec<RegistryFriendlyByteBuf, FluidKey> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.holderRegistry(Registries.FLUID), k -> BuiltInRegistries.FLUID.wrapAsHolder(k.fluid()),
            DataComponentPatch.STREAM_CODEC, FluidKey::components,
            (fluid, components) -> new FluidKey(fluid.value(), components));

    private final Fluid fluid;
    private final DataComponentPatch components;
    private final int hash;

    public FluidKey(Fluid fluid, DataComponentPatch components) {
        this.fluid = Objects.requireNonNull(fluid, "fluid");
        this.components = Objects.requireNonNull(components, "components");
        if (fluid == Fluids.EMPTY) {
            throw new IllegalArgumentException("the empty fluid is not storable");
        }
        this.hash = 31 * fluid.hashCode() + components.hashCode();
    }

    /** The key of a non-empty fluid stack. */
    public static FluidKey of(FluidStack stack) {
        return new FluidKey(stack.getFluid(), stack.getComponentsPatch());
    }

    public Fluid fluid() {
        return fluid;
    }

    public DataComponentPatch components() {
        return components;
    }

    public FluidStack toStack(int amount) {
        return new FluidStack(BuiltInRegistries.FLUID.wrapAsHolder(fluid), amount, components);
    }

    public Component name() {
        return toStack(1).getHoverName();
    }

    @Override
    public boolean equals(Object o) {
        return this == o || (o instanceof FluidKey k && hash == k.hash && fluid == k.fluid && components.equals(k.components));
    }

    @Override
    public int hashCode() {
        return hash;
    }

    @Override
    public String toString() {
        return BuiltInRegistries.FLUID.getKey(fluid) + (components.isEmpty() ? "" : components.toString());
    }
}
