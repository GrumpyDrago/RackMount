package dev.rackmount.content.item;

import dev.rackmount.config.RackmountConfig;
import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;

/**
 * Adds capacity to the network pool when installed in a UPS Rack (DESIGN.md §6.2). Holds no energy:
 * removing it loses whatever no longer fits.
 */
public final class BatteryModuleItem extends Item {

    private final int tier;

    public BatteryModuleItem(int tier, Properties properties) {
        super(properties);
        this.tier = tier;
    }

    public int tier() {
        return tier;
    }

    /** Capacity from config; read on the server (the client sees its own config copy). */
    public long capacity() {
        return RackmountConfig.batteryCapacity(tier);
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> tooltip, TooltipFlag flag) {
        if (RackmountConfig.SPEC.isLoaded()) {
            tooltip.add(Component.translatable("tooltip.rackmount.battery_module", capacity()).withStyle(ChatFormatting.GRAY));
        }
    }
}