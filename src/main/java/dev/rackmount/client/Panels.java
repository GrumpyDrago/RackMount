package dev.rackmount.client;

import java.util.Locale;
import net.minecraft.client.gui.GuiGraphics;

/** Flat, texture-free drawing for Rackmount screens (placeholder art, like the block textures). */
final class Panels {

    static final int TEXT = 0xFF404040;

    private Panels() {
    }

    /** A raised grey panel in the vanilla style. */
    static void panel(GuiGraphics g, int x, int y, int w, int h) {
        g.fill(x, y, x + w, y + h, 0xFF000000);
        g.fill(x + 1, y + 1, x + w - 1, y + h - 1, 0xFFC6C6C6);
        g.fill(x + 1, y + 1, x + w - 2, y + 2, 0xFFFFFFFF);
        g.fill(x + 1, y + 1, x + 2, y + h - 2, 0xFFFFFFFF);
        g.fill(x + 2, y + h - 2, x + w - 1, y + h - 1, 0xFF555555);
        g.fill(x + w - 2, y + 2, x + w - 1, y + h - 1, 0xFF555555);
    }

    /** A sunken 18x18 slot whose item sits at ({@code x + 1}, {@code y + 1}). */
    static void slot(GuiGraphics g, int x, int y) {
        g.fill(x, y, x + 18, y + 18, 0xFF8B8B8B);
        g.fill(x, y, x + 17, y + 1, 0xFF373737);
        g.fill(x, y, x + 1, y + 17, 0xFF373737);
        g.fill(x + 1, y + 17, x + 18, y + 18, 0xFFFFFFFF);
        g.fill(x + 17, y + 1, x + 18, y + 18, 0xFFFFFFFF);
    }

    /** The 3x9 inventory and the hotbar 58 pixels below, slots starting at ({@code x}, {@code y}). */
    static void playerInventory(GuiGraphics g, int x, int y) {
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 9; col++) {
                slot(g, x - 1 + col * 18, y - 1 + row * 18);
            }
        }
        for (int col = 0; col < 9; col++) {
            slot(g, x - 1 + col * 18, y + 57);
        }
    }

    /** 999, 1.2k, 34k, 5.6M, ... */
    /** A stored amount for a Terminal cell: an infinite supply (DESIGN.md §8.2) shows as ∞. */
    static String stock(long n) {
        return n >= dev.rackmount.core.storage.StorageUnit.INFINITE ? "\u221E" : compact(n);
    }

    /** A stored fluid or chemical amount in mB, shown in buckets. */
    static String stockBuckets(long mb) {
        return mb >= dev.rackmount.core.storage.StorageUnit.INFINITE ? "\u221E" : compact(mb / 1_000) + "B";
    }

    /** A stored amount for a tooltip, in full. */
    static String full(long n) {
        return n >= dev.rackmount.core.storage.StorageUnit.INFINITE ? "\u221E" : String.format("%,d", n);
    }

    static String compact(long n) {
        if (n < 1_000) {
            return Long.toString(n);
        }
        String[] units = {"k", "M", "G", "T", "P", "E"};
        double v = n;
        int u = -1;
        while (v >= 1_000 && u < units.length - 1) {
            v /= 1_000;
            u++;
        }
        return v < 10 ? String.format(Locale.ROOT, "%.1f%s", v, units[u]) : String.format(Locale.ROOT, "%d%s", (long) v, units[u]);
    }
}
