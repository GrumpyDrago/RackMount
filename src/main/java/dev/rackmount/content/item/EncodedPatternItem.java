package dev.rackmount.content.item;

import dev.rackmount.content.RackmountDataComponents;
import dev.rackmount.crafting.EncodedPattern;
import dev.rackmount.data.ServerTypes;
import java.util.List;
import java.util.Optional;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;

/**
 * An Encoded Pattern (DESIGN.md §9.1): a crafting or processing recipe for autocrafting, made in a
 * Pattern Terminal and installed in a Pattern Rack. The {@code pattern} component describes the
 * recipe; it holds no items (CLAUDE.md rule 6).
 */
public final class EncodedPatternItem extends Item {

    public EncodedPatternItem(Properties properties) {
        super(properties);
    }

    public static Optional<EncodedPattern> pattern(ItemStack stack) {
        return stack.getItem() instanceof EncodedPatternItem
                ? Optional.ofNullable(stack.get(RackmountDataComponents.PATTERN.get())).filter(EncodedPattern::valid)
                : Optional.empty();
    }

    public static ItemStack of(Item item, EncodedPattern pattern) {
        ItemStack stack = new ItemStack(item);
        stack.set(RackmountDataComponents.PATTERN.get(), pattern);
        return stack;
    }

    @Override
    public Component getName(ItemStack stack) {
        return pattern(stack).map(p -> (Component) Component.translatable("item.rackmount.encoded_pattern.for",
                p.primaryOutput().getHoverName())).orElseGet(() -> super.getName(stack));
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> tooltip, TooltipFlag flag) {
        Optional<EncodedPattern> found = pattern(stack);
        if (found.isEmpty()) {
            tooltip.add(Component.translatable("tooltip.rackmount.pattern.invalid").withStyle(ChatFormatting.RED));
            return;
        }
        EncodedPattern p = found.get();
        if (p.kind() == EncodedPattern.Kind.CRAFTING) {
            tooltip.add(Component.translatable("tooltip.rackmount.pattern.crafting").withStyle(ChatFormatting.GRAY));
        } else {
            Component machine = p.serverType().map(id -> ServerTypes.client().get(id))
                    .map(t -> t.item().getDescription()).orElse(Component.literal(p.serverType().map(Object::toString).orElse("?")));
            tooltip.add(Component.translatable("tooltip.rackmount.pattern.processing", machine).withStyle(ChatFormatting.GRAY));
        }
        tooltip.add(Component.translatable("tooltip.rackmount.pattern.inputs").withStyle(ChatFormatting.GRAY));
        p.inputCounts().forEach((k, n) -> tooltip.add(Component.literal("  " + n + " x ")
                .append(k.toStack(1).getHoverName()).withStyle(ChatFormatting.DARK_GRAY)));
        tooltip.add(Component.translatable("tooltip.rackmount.pattern.outputs").withStyle(ChatFormatting.GRAY));
        p.outputCounts().forEach((k, n) -> tooltip.add(Component.literal("  " + n + " x ")
                .append(k.toStack(1).getHoverName()).withStyle(ChatFormatting.DARK_GRAY)));
    }
}
