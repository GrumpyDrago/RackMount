package dev.rackmount.content.block;

import dev.rackmount.core.network.Topology;
import java.util.Locale;
import net.minecraft.util.StringRepresentable;

/** What the Controller shows (block state, drives its texture). */
public enum ControllerStatus implements StringRepresentable {
    /** Not part of a built network yet. */
    OFFLINE,
    ONLINE,
    /** One controller, but the pool cannot pay the infrastructure (DESIGN.md §6.4). */
    NO_POWER,
    CONFLICT,
    TOO_LARGE;

    public static ControllerStatus of(Topology.Status status) {
        return switch (status) {
            case ONLINE -> ONLINE;
            case CONFLICT -> CONFLICT;
            case TOO_LARGE -> TOO_LARGE;
            case NO_CONTROLLER -> OFFLINE; // cannot happen for a network containing a controller
        };
    }

    @Override
    public String getSerializedName() {
        return name().toLowerCase(Locale.ROOT);
    }
}
