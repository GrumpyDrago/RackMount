package dev.rackmount.content.block;

import java.util.Locale;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.level.block.state.properties.EnumProperty;

/** What a rack shows (block state, drives its texture). Set by the main thread only. */
public enum RackStatus implements StringRepresentable {
    /** Not part of a working network. */
    OFFLINE,
    ONLINE,
    /** Shut down for lack of power (DESIGN.md §6.4). */
    NO_POWER,
    /** Disabled because the network is out of ports (DESIGN.md §5). */
    NO_PORT;

    public static final EnumProperty<RackStatus> PROPERTY = EnumProperty.create("status", RackStatus.class);

    @Override
    public String getSerializedName() {
        return name().toLowerCase(Locale.ROOT);
    }
}