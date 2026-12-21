package dev.rackmount.content;

import dev.rackmount.core.power.PowerWarning;
import java.util.Locale;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;

/** Text for a network's power warning (DESIGN.md §6.5), shared by the Controller screen and Jade. */
public final class PowerMessages {

    private PowerMessages() {
    }

    /** The warning line, or null when there is nothing to warn about. */
    public static Component warning(PowerWarning w) {
        return switch (w.kind()) {
            case NONE -> null;
            case OVER_CAPACITY -> Component.translatable("power.rackmount.warning.over_capacity", fe(w.demand()))
                    .withStyle(ChatFormatting.RED);
            case SHORTAGE -> Component.translatable("power.rackmount.warning.shortage", fe(w.input()), fe(w.demand()))
                    .withStyle(ChatFormatting.RED);
            case DRAINING -> Component.translatable("power.rackmount.warning.draining", fe(w.demand() - w.input()),
                    duration(w.ticksLeft())).withStyle(ChatFormatting.GOLD);
        };
    }

    public static String fe(long n) {
        return String.format(Locale.ROOT, "%,d", n);
    }

    /** Game ticks as "1h 5m", "3m 20s" or "45s". */
    public static String duration(long ticks) {
        long s = Math.max(0, ticks) / 20;
        if (s >= 3600) {
            return (s / 3600) + "h " + (s % 3600 / 60) + "m";
        }
        return s >= 60 ? (s / 60) + "m " + (s % 60) + "s" : s + "s";
    }
}
