package dev.rackmount.content.item;

import dev.rackmount.content.RackmountDataComponents;
import dev.rackmount.core.security.Permission;
import dev.rackmount.security.CardHolder;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.common.util.FakePlayer;

/**
 * Access Card (DESIGN.md §10): blank until a player right-clicks it, which binds it to that player.
 * The holder hands it to a Security Rack's owner, who sets its permissions in the rack. A stolen
 * card does nothing for anyone else. Its holder can sneak-right-click it to make it blank again.
 */
public final class AccessCardItem extends Item {

    /** What a freshly bound card allows. */
    public static final int DEFAULT_PERMISSIONS = Permission.mask(Permission.VIEW, Permission.INSERT, Permission.EXTRACT);

    public AccessCardItem(Properties properties) {
        super(properties);
    }

    public static Optional<CardHolder> holder(ItemStack stack) {
        return stack.getItem() instanceof AccessCardItem
                ? Optional.ofNullable(stack.get(RackmountDataComponents.CARD_HOLDER.get())) : Optional.empty();
    }

    /**
     * Whether {@code stack} is a bound card of either kind (an Access Card bound to a player or a
     * Team Access Card bound to a team): what a Security Rack slot takes.
     */
    public static boolean isBound(ItemStack stack) {
        return holder(stack).isPresent() || TeamAccessCardItem.team(stack).isPresent();
    }

    public static int permissions(ItemStack stack) {
        Integer p = stack.get(RackmountDataComponents.CARD_PERMISSIONS.get());
        return p == null ? 0 : p & Permission.ALL;
    }

    /** A card bound to {@code holder} with {@code permissions} (tests, the rack screen). */
    public static ItemStack bound(Item card, CardHolder holder, int permissions) {
        ItemStack stack = new ItemStack(card);
        stack.set(RackmountDataComponents.CARD_HOLDER.get(), holder);
        stack.set(RackmountDataComponents.CARD_PERMISSIONS.get(), permissions);
        return stack;
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (level.isClientSide || player instanceof FakePlayer) {
            return InteractionResultHolder.sidedSuccess(stack, level.isClientSide);
        }
        Optional<CardHolder> holder = holder(stack);
        if (holder.isEmpty()) {
            if (stack.getCount() > 1) {
                // Bind one card off the stack.
                ItemStack one = stack.split(1);
                bind(one, player);
                player.getInventory().placeItemBackInInventory(one);
            } else {
                bind(stack, player);
            }
            player.displayClientMessage(Component.translatable("message.rackmount.card.bound"), true);
        } else if (player.isSecondaryUseActive() && holder.get().id().equals(player.getUUID())) {
            stack.remove(RackmountDataComponents.CARD_HOLDER.get());
            stack.remove(RackmountDataComponents.CARD_PERMISSIONS.get());
            player.displayClientMessage(Component.translatable("message.rackmount.card.cleared"), true);
        } else {
            player.displayClientMessage(Component.translatable("tooltip.rackmount.card.holder", holder.get().name()), true);
        }
        return InteractionResultHolder.consume(stack);
    }

    private static void bind(ItemStack stack, Player player) {
        stack.set(RackmountDataComponents.CARD_HOLDER.get(), new CardHolder(player.getUUID(), player.getGameProfile().getName()));
        stack.set(RackmountDataComponents.CARD_PERMISSIONS.get(), DEFAULT_PERMISSIONS);
    }

    @Override
    public Component getName(ItemStack stack) {
        return Component.translatable(holder(stack).isPresent() ? "item.rackmount.access_card.bound" : "item.rackmount.access_card");
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> tooltip, TooltipFlag flag) {
        Optional<CardHolder> holder = holder(stack);
        if (holder.isEmpty()) {
            tooltip.add(Component.translatable("tooltip.rackmount.card.blank").withStyle(ChatFormatting.GRAY));
            return;
        }
        tooltip.add(Component.translatable("tooltip.rackmount.card.holder", holder.get().name()).withStyle(ChatFormatting.GRAY));
        permissionsTooltip(stack, tooltip);
    }

    /** The card's permissions as a tooltip line (both card kinds). */
    static void permissionsTooltip(ItemStack stack, List<Component> tooltip) {
        int mask = permissions(stack);
        MutableComponent list = Component.empty();
        boolean first = true;
        for (Permission p : Permission.values()) {
            if ((mask & p.bit()) != 0) {
                if (!first) {
                    list.append(", ");
                }
                list.append(Component.translatable("permission.rackmount." + p.name().toLowerCase(Locale.ROOT)));
                first = false;
            }
        }
        tooltip.add(first ? Component.translatable("tooltip.rackmount.card.none").withStyle(ChatFormatting.DARK_GRAY)
                : list.withStyle(ChatFormatting.DARK_AQUA));
    }
}
