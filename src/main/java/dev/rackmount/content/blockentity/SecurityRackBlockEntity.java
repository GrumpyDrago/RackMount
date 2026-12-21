package dev.rackmount.content.blockentity;

import dev.rackmount.config.RackmountConfig;
import dev.rackmount.content.RackmountBlockEntities;
import dev.rackmount.content.RackmountDataComponents;
import dev.rackmount.content.item.AccessCardItem;
import dev.rackmount.content.item.TeamAccessCardItem;
import dev.rackmount.core.security.Permission;
import dev.rackmount.core.security.SecurityPolicy;
import dev.rackmount.security.CardHolder;
import dev.rackmount.world.NetworkManager;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.NonNullList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;

/**
 * The Security Rack (DESIGN.md §10): its owner (the player who placed it) may do everything; every
 * other player only what the Bound Access Cards in its 18 slots allow, and the Team Access Cards
 * for the teams they are in (Phase 21). Main thread only; never
 * ticks. Any change re-judges the network's rules and BUILD.
 */
public final class SecurityRackBlockEntity extends RackBlockEntity {

    /** Fixed screen layout (two rows), not a balance number. */
    public static final int SLOTS = 18;

    private final NonNullList<ItemStack> cards = NonNullList.withSize(SLOTS, ItemStack.EMPTY);
    private final Container slots = new Cards();
    private CardHolder owner;

    public SecurityRackBlockEntity(BlockPos pos, BlockState state) {
        super(RackmountBlockEntities.SECURITY_RACK.get(), pos, state, true);
    }

    @Override
    public long draw() {
        return RackmountConfig.SECURITY_RACK_IDLE.get();
    }

    @Override
    public int ports() {
        return RackmountConfig.SECURITY_RACK_PORTS.get();
    }

    public Optional<CardHolder> owner() {
        return Optional.ofNullable(owner);
    }

    public void setOwner(CardHolder owner) {
        this.owner = owner;
        changed();
    }

    public Container slots() {
        return slots;
    }

    /** The rules this rack sets. */
    public SecurityPolicy policy() {
        List<Map.Entry<UUID, Integer>> grants = new ArrayList<>();
        List<Map.Entry<String, Integer>> teams = new ArrayList<>();
        for (ItemStack card : cards) {
            AccessCardItem.holder(card).ifPresent(h -> grants.add(Map.entry(h.id(), AccessCardItem.permissions(card))));
            TeamAccessCardItem.team(card).ifPresent(t -> teams.add(Map.entry(t.key(), AccessCardItem.permissions(card))));
        }
        return SecurityPolicy.secured(owner().map(CardHolder::id), grants, teams);
    }

    /** Server side: toggles {@code permission} on the card in {@code slot}. */
    public void toggle(int slot, Permission permission) {
        ItemStack card = cards.get(slot);
        if (!AccessCardItem.isBound(card)) {
            return;
        }
        card.set(RackmountDataComponents.CARD_PERMISSIONS.get(), AccessCardItem.permissions(card) ^ permission.bit());
        changed();
    }

    public List<ItemStack> removeAll() {
        List<ItemStack> all = new ArrayList<>();
        for (int i = 0; i < SLOTS; i++) {
            if (!cards.get(i).isEmpty()) {
                all.add(cards.get(i));
                cards.set(i, ItemStack.EMPTY);
            }
        }
        setChanged();
        return all;
    }

    private void changed() {
        setChanged();
        if (level instanceof ServerLevel serverLevel) {
            NetworkManager.get(serverLevel).securityChanged(worldPosition);
        }
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        ContainerHelper.saveAllItems(tag, cards, registries);
        if (owner != null) {
            CardHolder.CODEC.encodeStart(registries.createSerializationContext(NbtOps.INSTANCE), owner).result()
                    .ifPresent(t -> tag.put("owner", t));
        }
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        for (int i = 0; i < SLOTS; i++) {
            cards.set(i, ItemStack.EMPTY);
        }
        ContainerHelper.loadAllItems(tag, cards, registries);
        owner = tag.contains("owner")
                ? CardHolder.CODEC.parse(registries.createSerializationContext(NbtOps.INSTANCE), tag.get("owner")).result().orElse(null)
                : null;
    }

    /** The card slots: bound Access Cards and Team Access Cards only, one per slot. */
    private final class Cards implements Container {

        @Override
        public int getContainerSize() {
            return SLOTS;
        }

        @Override
        public boolean isEmpty() {
            return cards.stream().allMatch(ItemStack::isEmpty);
        }

        @Override
        public ItemStack getItem(int slot) {
            return cards.get(slot);
        }

        @Override
        public ItemStack removeItem(int slot, int amount) {
            ItemStack removed = ContainerHelper.removeItem(cards, slot, amount);
            if (!removed.isEmpty()) {
                changed();
            }
            return removed;
        }

        @Override
        public ItemStack removeItemNoUpdate(int slot) {
            ItemStack removed = ContainerHelper.takeItem(cards, slot);
            if (!removed.isEmpty()) {
                changed();
            }
            return removed;
        }

        @Override
        public void setItem(int slot, ItemStack stack) {
            cards.set(slot, stack);
            changed();
        }

        @Override
        public int getMaxStackSize() {
            return 1;
        }

        @Override
        public boolean canPlaceItem(int slot, ItemStack stack) {
            return AccessCardItem.isBound(stack);
        }

        @Override
        public void setChanged() {
            SecurityRackBlockEntity.this.setChanged();
        }

        @Override
        public boolean stillValid(Player player) {
            return Container.stillValidBlockEntity(SecurityRackBlockEntity.this, player);
        }

        @Override
        public void clearContent() {
            removeAll();
            changed();
        }
    }
}
