package dev.rackmount.storage;

import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;

/**
 * Everything Rackmount needs from a chemical mod, without its classes (CLAUDE.md rule 7). With
 * Mekanism, {@code compat.mekanism} installs the real bridge at mod construction; otherwise
 * {@link #NONE} answers that there are no chemicals anywhere.
 */
public interface ChemicalBridge {

    /** A chemical and an amount (mB). */
    record Amount(ChemicalKey key, long amount) {
    }

    /** A chemical handler of a block or an item, as Rackmount uses it. */
    interface Handler {
        /** How much of {@code key} it holds. */
        long amount(ChemicalKey key);

        /** What it holds, by chemical. */
        java.util.Map<ChemicalKey, Long> contents();

        /** Inserts up to {@code amount}; returns how much went in (or would, if {@code simulate}). */
        long insert(ChemicalKey key, long amount, boolean simulate);

        /** Extracts up to {@code amount}; returns how much came out (or would, if {@code simulate}). */
        long extract(ChemicalKey key, long amount, boolean simulate);
    }

    boolean present();

    /** Whether {@code key} names a known chemical. */
    boolean exists(ChemicalKey key);

    Component name(ChemicalKey key);

    /** The chemical's texture in the block atlas, for drawing it (client). */
    default net.minecraft.resources.ResourceLocation icon(ChemicalKey key) {
        return net.minecraft.resources.ResourceLocation.withDefaultNamespace("missingno"); // the missing sprite
    }

    /** The chemical's tint, ARGB or RGB (client). */
    default int tint(ChemicalKey key) {
        return 0xFFFFFFFF;
    }

    /** The chemical's id in Mekanism's synced registry (same on client and server), or -1. */
    int rawId(ChemicalKey key);

    Optional<ChemicalKey> byRawId(int id);

    /** The chemical handler on {@code side} (null: the whole block) of the block at {@code pos}, if any. Main thread. */
    Optional<Handler> block(ServerLevel level, BlockPos pos, Direction side);

    /**
     * The chemical handler of an item (a Mekanism chemical tank), if any. Changes made through it
     * change {@code stack}, which must be a stack of one.
     */
    Optional<Handler> item(ItemStack stack);

    /** The chemical an item holds, if any (for filters and display). */
    default Optional<Amount> contained(ItemStack stack) {
        return item(stack.copyWithCount(1)).flatMap(h -> h.contents().entrySet().stream().findFirst()
                .map(e -> new Amount(e.getKey(), e.getValue())));
    }

    ChemicalBridge NONE = new ChemicalBridge() {
        @Override
        public boolean present() {
            return false;
        }

        @Override
        public boolean exists(ChemicalKey key) {
            return false;
        }

        @Override
        public Component name(ChemicalKey key) {
            return Component.literal(key.id().toString());
        }

        @Override
        public int rawId(ChemicalKey key) {
            return -1;
        }

        @Override
        public Optional<ChemicalKey> byRawId(int id) {
            return Optional.empty();
        }

        @Override
        public Optional<Handler> block(ServerLevel level, BlockPos pos, Direction side) {
            return Optional.empty();
        }

        @Override
        public Optional<Handler> item(ItemStack stack) {
            return Optional.empty();
        }
    };

    /** The installed bridge. */
    static ChemicalBridge get() {
        return Installed.bridge;
    }

    /** Called once by {@code compat.mekanism} at mod construction. */
    static void install(ChemicalBridge bridge) {
        Installed.bridge = bridge;
    }

    /** Holds the installed bridge. */
    final class Installed {
        private static volatile ChemicalBridge bridge = NONE;

        private Installed() {
        }
    }
}
