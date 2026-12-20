package dev.rackmount.crafting;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.rackmount.processing.MachineHandlers;
import dev.rackmount.storage.ItemKey;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/**
 * What an Encoded Pattern holds (DESIGN.md §9.1). Immutable. Encoded in a Pattern Terminal, which
 * looks the outputs up from the recipe: a pattern never claims more than its machine makes.
 *
 * <ul>
 * <li>{@link Kind#CRAFTING}: a crafting-table recipe; {@code inputs} is the 3x3 grid (9 entries,
 * empty stacks for empty cells), run by an Assembler (handler {@code rackmount:crafting}).</li>
 * <li>{@link Kind#PROCESSING}: a Machine Server recipe; {@code inputs} are the machine's input
 * slots in order, run by a Machine Rack of {@code serverType}; {@code selected} is the stonecutter
 * output.</li>
 * </ul>
 *
 * <p>{@code outputs} include byproducts (crafting remainders such as empty buckets). Players never
 * see a pattern's items as items: they are a description, not contents (CLAUDE.md rule 6).
 */
public record EncodedPattern(Kind kind, List<ItemStack> inputs, List<ItemStack> outputs,
                             Optional<ResourceLocation> serverType, Optional<Item> selected) {

    public enum Kind implements StringRepresentable {
        CRAFTING, PROCESSING;

        public static final Codec<Kind> CODEC = StringRepresentable.fromEnum(Kind::values);

        @Override
        public String getSerializedName() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    public static final int GRID = 9;

    public static final Codec<EncodedPattern> CODEC = RecordCodecBuilder.create(i -> i.group(
            Kind.CODEC.fieldOf("kind").forGetter(EncodedPattern::kind),
            ItemStack.OPTIONAL_CODEC.listOf().fieldOf("inputs").forGetter(EncodedPattern::inputs),
            ItemStack.CODEC.listOf().fieldOf("outputs").forGetter(EncodedPattern::outputs),
            ResourceLocation.CODEC.optionalFieldOf("server_type").forGetter(EncodedPattern::serverType),
            BuiltInRegistries.ITEM.byNameCodec().optionalFieldOf("selected").forGetter(EncodedPattern::selected)
    ).apply(i, EncodedPattern::new));

    public static final StreamCodec<RegistryFriendlyByteBuf, EncodedPattern> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.idMapper(i -> Kind.values()[Math.floorMod(i, Kind.values().length)], Kind::ordinal),
            EncodedPattern::kind,
            ItemStack.OPTIONAL_LIST_STREAM_CODEC, EncodedPattern::inputs,
            ItemStack.LIST_STREAM_CODEC, EncodedPattern::outputs,
            ByteBufCodecs.optional(ResourceLocation.STREAM_CODEC), EncodedPattern::serverType,
            ByteBufCodecs.optional(ByteBufCodecs.registry(Registries.ITEM)), EncodedPattern::selected,
            EncodedPattern::new);

    public EncodedPattern {
        Objects.requireNonNull(kind, "kind");
        inputs = inputs.stream().map(ItemStack::copy).toList();
        outputs = outputs.stream().filter(s -> !s.isEmpty()).map(ItemStack::copy).toList();
        Objects.requireNonNull(serverType, "serverType");
        Objects.requireNonNull(selected, "selected");
    }

    public static EncodedPattern crafting(List<ItemStack> grid, List<ItemStack> outputs) {
        return new EncodedPattern(Kind.CRAFTING, grid, outputs, Optional.empty(), Optional.empty());
    }

    public static EncodedPattern processing(ResourceLocation type, List<ItemStack> inputs, List<ItemStack> outputs,
                                            Item selected) {
        return new EncodedPattern(Kind.PROCESSING, inputs, outputs, Optional.of(type), Optional.ofNullable(selected));
    }

    /** What a machine must offer to run it: {@code handler:<id>} for crafting, {@code type:<id>} for processing. */
    public String target() {
        return kind == Kind.CRAFTING ? handlerTarget(MachineHandlers.CRAFTING)
                : typeTarget(serverType.orElseThrow());
    }

    public static String handlerTarget(ResourceLocation handler) {
        return "handler:" + handler;
    }

    public static String typeTarget(ResourceLocation type) {
        return "type:" + type;
    }

    /** Inputs of one craft, merged by item. */
    public Map<ItemKey, Long> inputCounts() {
        return counts(inputs);
    }

    /** Outputs of one craft, merged by item. */
    public Map<ItemKey, Long> outputCounts() {
        return counts(outputs);
    }

    /** The first output (what the pattern is "for"). */
    public ItemStack primaryOutput() {
        return outputs.isEmpty() ? ItemStack.EMPTY : outputs.get(0);
    }

    public boolean valid() {
        return !outputs.isEmpty() && inputs.stream().anyMatch(s -> !s.isEmpty())
                && (kind == Kind.CRAFTING ? inputs.size() == GRID : serverType.isPresent());
    }

    private static Map<ItemKey, Long> counts(List<ItemStack> stacks) {
        Map<ItemKey, Long> out = new LinkedHashMap<>();
        for (ItemStack s : stacks) {
            if (!s.isEmpty()) {
                out.merge(ItemKey.of(s), (long) s.getCount(), Long::sum);
            }
        }
        return out;
    }

    /** Copies of the input slots (for a machine handler). */
    public List<ItemStack> inputSlots() {
        List<ItemStack> out = new ArrayList<>(inputs.size());
        inputs.forEach(s -> out.add(s.copy()));
        return out;
    }

    // ItemStack has identity equality: compare by content so equal patterns merge in plans.

    @Override
    public boolean equals(Object o) {
        return o instanceof EncodedPattern p && kind == p.kind && serverType.equals(p.serverType)
                && selected.equals(p.selected) && ItemStack.listMatches(inputs, p.inputs)
                && ItemStack.listMatches(outputs, p.outputs);
    }

    @Override
    public int hashCode() {
        int h = Objects.hash(kind, serverType, selected);
        for (ItemStack s : inputs) {
            h = h * 31 + ItemStack.hashItemAndComponents(s) * 7 + s.getCount();
        }
        for (ItemStack s : outputs) {
            h = h * 31 + ItemStack.hashItemAndComponents(s) * 7 + s.getCount();
        }
        return h;
    }
}
