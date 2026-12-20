package dev.rackmount.content.item;

import dev.rackmount.content.RackmountDataComponents;
import dev.rackmount.data.ServerType;
import dev.rackmount.data.ServerTypes;
import java.util.List;
import java.util.Optional;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;

/**
 * The Machine Server (DESIGN.md §3.2, §7.1): one item whose {@code server_type} data component says
 * which machine it runs. A server whose type is not loaded shows "Unknown type" and does nothing,
 * but is kept.
 */
public final class MachineServerItem extends Item {

    public MachineServerItem(Properties properties) {
        super(properties);
    }

    public static Optional<ResourceLocation> typeId(ItemStack stack) {
        return Optional.ofNullable(stack.get(RackmountDataComponents.SERVER_TYPE.get()));
    }

    /** A Machine Server of {@code type}. */
    public static ItemStack of(Item item, ResourceLocation type) {
        ItemStack stack = new ItemStack(item);
        stack.set(RackmountDataComponents.SERVER_TYPE.get(), type);
        return stack;
    }

    /** The type as the client knows it (tooltips) or the server (everything else). */
    private static Optional<ServerType> known(ResourceLocation id, boolean client) {
        return Optional.ofNullable(client ? ServerTypes.client().get(id) : ServerTypes.all().get(id));
    }

    @Override
    public Component getName(ItemStack stack) {
        Optional<ResourceLocation> id = typeId(stack);
        if (id.isPresent()) {
            Optional<ServerType> type = known(id.get(), true).or(() -> known(id.get(), false));
            if (type.isPresent()) {
                return Component.translatable("item.rackmount.machine_server.typed", type.get().item().getDescription());
            }
        }
        return super.getName(stack);
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> tooltip, TooltipFlag flag) {
        Optional<ResourceLocation> id = typeId(stack);
        if (id.isEmpty()) {
            tooltip.add(Component.translatable("tooltip.rackmount.machine_server.no_type").withStyle(ChatFormatting.RED));
            return;
        }
        Optional<ServerType> type = known(id.get(), true).or(() -> known(id.get(), false));
        if (type.isEmpty()) {
            tooltip.add(Component.translatable("tooltip.rackmount.machine_server.unknown", id.get().toString())
                    .withStyle(ChatFormatting.RED));
            return;
        }
        ServerType t = type.get();
        tooltip.add(Component.translatable("tooltip.rackmount.machine_server.tier", t.tier()).withStyle(ChatFormatting.GRAY));
        tooltip.add(Component.translatable("tooltip.rackmount.machine_server.energy", t.energyPerTick(), t.idleEnergyPerTick())
                .withStyle(ChatFormatting.GRAY));
        if (flag.isAdvanced()) {
            tooltip.add(Component.literal(id.get().toString()).withStyle(ChatFormatting.DARK_GRAY));
        }
    }
}
