package dev.rackmount.content.block;

import net.minecraft.util.StringRepresentable;

/**
 * What one side of a cable shows (DESIGN.md §3.1): nothing, an arm to a connected network block, or
 * an Interface Adapter sitting flat against the block on that side. Block state, visual and part
 * layout only; real connectivity comes from the flood fill.
 *
 * <p>The serialized names of {@link #NONE} and {@link #CABLE} are "false" and "true": cables saved
 * before adapters existed used boolean side properties, and keep their look when loaded.
 */
public enum CableSide implements StringRepresentable {
    NONE("false"),
    CABLE("true"),
    ADAPTER("adapter");

    private final String name;

    CableSide(String name) {
        this.name = name;
    }

    @Override
    public String getSerializedName() {
        return name;
    }
}
