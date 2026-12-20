package dev.rackmount.core.network;

/**
 * Cable color (DESIGN.md §4). {@link #NONE} is uncolored. The 16 colors follow Minecraft's dye order,
 * so the mod side can map them by {@code ordinal() - 1}.
 */
public enum NodeColor {
    NONE,
    WHITE, ORANGE, MAGENTA, LIGHT_BLUE, YELLOW, LIME, PINK, GRAY,
    LIGHT_GRAY, CYAN, PURPLE, BLUE, BROWN, GREEN, RED, BLACK;

    /** Same color connects; uncolored connects to everything; different colors never connect. */
    public boolean connectsTo(NodeColor other) {
        return this == NONE || other == NONE || this == other;
    }
}
