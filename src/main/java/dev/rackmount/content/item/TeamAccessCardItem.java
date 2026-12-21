package dev.rackmount.content.item;

import dev.rackmount.content.RackmountDataComponents;
import dev.rackmount.security.TeamRef;
import dev.rackmount.security.Teams;
import java.util.List;
import java.util.Optional;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.common.util.FakePlayer;

/**
 * Team Access Card (DESIGN.md §10, Phase 21): blank until a player in a team (FTB Teams party or
 * Open Parties and Claims party) right-clicks it, which binds it to that team. In a Security Rack it
 * gives every current member of the team its permissions, set in the rack like an Access Card's;
 * a player who leaves the team loses them. A member can sneak-right-click it to make it blank again.
 * Without a team mod it cannot be bound.
 */
public final class TeamAccessCardItem extends Item {

    public TeamAccessCardItem(Properties properties) {
        super(properties);
    }

    public static Optional<TeamRef> team(ItemStack stack) {
        return stack.getItem() instanceof TeamAccessCardItem
                ? Optional.ofNullable(stack.get(RackmountDataComponents.CARD_TEAM.get())) : Optional.empty();
    }

    /** A card bound to {@code team} with {@code permissions} (tests, the rack screen). */
    public static ItemStack bound(Item card, TeamRef team, int permissions) {
        ItemStack stack = new ItemStack(card);
        stack.set(RackmountDataComponents.CARD_TEAM.get(), team);
        stack.set(RackmountDataComponents.CARD_PERMISSIONS.get(), permissions);
        return stack;
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (!(player instanceof ServerPlayer sp) || player instanceof FakePlayer) {
            return InteractionResultHolder.sidedSuccess(stack, level.isClientSide);
        }
        use(sp, stack);
        return InteractionResultHolder.consume(stack);
    }

    /** Binds a blank card to the player's team, or clears a bound one (sneaking, members only). */
    public static void use(ServerPlayer player, ItemStack stack) {
        Optional<TeamRef> bound = team(stack);
        if (bound.isEmpty()) {
            if (!Teams.any()) {
                player.displayClientMessage(Component.translatable("message.rackmount.team_card.no_team_mod"), true);
                return;
            }
            Optional<TeamRef> team = Teams.teamToBind(player.server, player.getUUID());
            if (team.isEmpty()) {
                player.displayClientMessage(Component.translatable("message.rackmount.team_card.no_team"), true);
                return;
            }
            ItemStack target = stack;
            if (stack.getCount() > 1) {
                target = stack.split(1); // bind one card off the stack
            }
            target.set(RackmountDataComponents.CARD_TEAM.get(), team.get());
            target.set(RackmountDataComponents.CARD_PERMISSIONS.get(), AccessCardItem.DEFAULT_PERMISSIONS);
            if (target != stack) {
                player.getInventory().placeItemBackInInventory(target);
            }
            player.displayClientMessage(Component.translatable("message.rackmount.team_card.bound", team.get().name()), true);
        } else if (player.isSecondaryUseActive()
                && Teams.keysOf(player.server, player.getUUID()).contains(bound.get().key())) {
            stack.remove(RackmountDataComponents.CARD_TEAM.get());
            stack.remove(RackmountDataComponents.CARD_PERMISSIONS.get());
            player.displayClientMessage(Component.translatable("message.rackmount.card.cleared"), true);
        } else {
            player.displayClientMessage(Component.translatable("tooltip.rackmount.team_card.team", bound.get().name()), true);
        }
    }

    @Override
    public Component getName(ItemStack stack) {
        return Component.translatable(team(stack).isPresent() ? "item.rackmount.team_access_card.bound" : "item.rackmount.team_access_card");
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> tooltip, TooltipFlag flag) {
        Optional<TeamRef> team = team(stack);
        if (team.isEmpty()) {
            tooltip.add(Component.translatable("tooltip.rackmount.team_card.blank").withStyle(ChatFormatting.GRAY));
            return;
        }
        tooltip.add(Component.translatable("tooltip.rackmount.team_card.team", team.get().name()).withStyle(ChatFormatting.GRAY));
        tooltip.add(Component.translatable("tooltip.rackmount.team_card.mod." + team.get().provider()).withStyle(ChatFormatting.DARK_GRAY));
        AccessCardItem.permissionsTooltip(stack, tooltip);
    }
}
