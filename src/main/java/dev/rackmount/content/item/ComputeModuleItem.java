package dev.rackmount.content.item;

import dev.rackmount.config.RackmountConfig;
import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;

/**
 * A Compute Rack module (DESIGN.md §9.2): a Memory Module (items in flight per job) or a
 * Co-processor (parallel jobs). Numbers come from config.
 */
public final class ComputeModuleItem extends Item {

    public enum Kind { MEMORY, COPROCESSOR }

    private final Kind kind;
    private final int tier;

    public ComputeModuleItem(Kind kind, int tier, Properties properties) {
        super(properties);
        this.kind = kind;
        this.tier = tier;
    }

    public Kind kind() {
        return kind;
    }

    public int tier() {
        return tier;
    }

    /** Memory: items per job; Co-processor: parallel jobs. Read on the server. */
    public long value() {
        return kind == Kind.MEMORY ? RackmountConfig.memoryCapacity(tier) : RackmountConfig.coprocessorJobs(tier);
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> tooltip, TooltipFlag flag) {
        if (RackmountConfig.SPEC.isLoaded()) {
            tooltip.add(Component.translatable(kind == Kind.MEMORY ? "tooltip.rackmount.memory_module"
                    : "tooltip.rackmount.coprocessor", value()).withStyle(ChatFormatting.GRAY));
        }
    }
}
