package dev.rackmount.content.item;

import dev.rackmount.config.RackmountConfig;
import dev.rackmount.content.RackmountDataComponents;
import dev.rackmount.storage.StorageKind;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;

/**
 * An Item or Fluid Storage Server T1-T4 (DESIGN.md §3.2, §8.2). Holds only a UUID; the contents live
 * in the storage registry (CLAUDE.md rule 6). A new server gets its id when it is first put in a
 * Storage Rack.
 *
 * <p>Tier 0 is an infinite server (DESIGN.md §8.2): it supplies one key without end, takes no
 * inserts and has no contents. It still gets an id, so the same mounting rules apply to it.
 */
public final class StorageServerItem extends Item {

    private final StorageKind<?> kind;
    private final int tier;
    /** What an infinite server supplies (an ItemKey or FluidKey of {@link #kind}); null otherwise. */
    private final Supplier<?> supply;

    public StorageServerItem(StorageKind<?> kind, int tier, Properties properties) {
        super(properties);
        if (tier < 1 || tier > 4) {
            throw new IllegalArgumentException("no storage tier " + tier);
        }
        this.kind = kind;
        this.tier = tier;
        this.supply = null;
    }

    private StorageServerItem(StorageKind<?> kind, Supplier<?> supply, Properties properties) {
        super(properties);
        this.kind = kind;
        this.tier = 0;
        this.supply = supply;
    }

    /** An infinite server of {@code supply}, a key of {@code kind} made when first needed. */
    public static <K> StorageServerItem infinite(StorageKind<K> kind, Supplier<K> supply, Properties properties) {
        return new StorageServerItem(kind, supply, properties);
    }

    public boolean isInfinite() {
        return supply != null;
    }

    /** The key an infinite server supplies, or null for a normal server. Call once registries are loaded. */
    public Object supply() {
        return supply == null ? null : supply.get();
    }

    public StorageKind<?> kind() {
        return kind;
    }

    public int tier() {
        return tier;
    }

    /** Capacity in items or mB, from config. */
    public long capacity() {
        if (isInfinite()) {
            return 0;
        }
        if (kind == StorageKind.FLUID) {
            return RackmountConfig.FLUID_STORAGE_BUCKETS[tier - 1].get() * 1_000L;
        }
        if (kind == StorageKind.CHEMICAL) {
            return RackmountConfig.CHEMICAL_STORAGE_BUCKETS[tier - 1].get() * 1_000L;
        }
        return RackmountConfig.ITEM_STORAGE_CAPACITY[tier - 1].get();
    }

    public int typeLimit() {
        if (isInfinite()) {
            return 1;
        }
        if (kind == StorageKind.FLUID) {
            return RackmountConfig.FLUID_TYPE_LIMIT.get();
        }
        if (kind == StorageKind.CHEMICAL) {
            return RackmountConfig.CHEMICAL_TYPE_LIMIT.get();
        }
        return RackmountConfig.ITEM_TYPE_LIMIT.get();
    }

    /** Draw while installed in a Storage Rack. */
    public long idleDraw() {
        if (isInfinite()) {
            return kind == StorageKind.FLUID ? RackmountConfig.INFINITE_WATER_IDLE.get() : RackmountConfig.INFINITE_COBBLESTONE_IDLE.get();
        }
        if (kind == StorageKind.FLUID) {
            return RackmountConfig.FLUID_STORAGE_IDLE[tier - 1].get();
        }
        if (kind == StorageKind.CHEMICAL) {
            return RackmountConfig.CHEMICAL_STORAGE_IDLE[tier - 1].get();
        }
        return RackmountConfig.ITEM_STORAGE_IDLE[tier - 1].get();
    }

    public static Optional<UUID> id(ItemStack stack) {
        return Optional.ofNullable(stack.get(RackmountDataComponents.STORAGE_ID.get()));
    }

    /** Server side: gives a new server its id. Returns the id. */
    public static UUID ensureId(ItemStack stack) {
        UUID id = stack.get(RackmountDataComponents.STORAGE_ID.get());
        if (id == null) {
            id = UUID.randomUUID();
            stack.set(RackmountDataComponents.STORAGE_ID.get(), id);
        }
        return id;
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> tooltip, TooltipFlag flag) {
        if (isInfinite()) {
            tooltip.add(Component.translatable("tooltip.rackmount.infinite_storage").withStyle(ChatFormatting.GRAY));
        } else if (RackmountConfig.SPEC.isLoaded()) {
            if (kind == StorageKind.CHEMICAL) {
                tooltip.add(Component.translatable("tooltip.rackmount.chemical_storage",
                        String.format("%,d", capacity() / 1_000L), typeLimit()).withStyle(ChatFormatting.GRAY));
                if (!dev.rackmount.storage.ChemicalBridge.get().present()) {
                    tooltip.add(Component.translatable("tooltip.rackmount.needs_mekanism").withStyle(ChatFormatting.RED));
                }
            } else if (kind == StorageKind.FLUID) {
                tooltip.add(Component.translatable("tooltip.rackmount.fluid_storage",
                        String.format("%,d", capacity() / 1_000L), typeLimit()).withStyle(ChatFormatting.GRAY));
            } else {
                tooltip.add(Component.translatable("tooltip.rackmount.item_storage",
                        String.format("%,d", capacity()), typeLimit()).withStyle(ChatFormatting.GRAY));
            }
        }
        id(stack).ifPresentOrElse(
                id -> tooltip.add(Component.translatable("tooltip.rackmount.storage_id",
                        id.toString().substring(0, 8)).withStyle(ChatFormatting.DARK_GRAY)),
                () -> tooltip.add(Component.translatable("tooltip.rackmount.storage_new").withStyle(ChatFormatting.DARK_GRAY)));
    }
}
