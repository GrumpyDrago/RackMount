package dev.rackmount.core.power;

/**
 * Whether a network takes in too little energy for what it draws (DESIGN.md §6.5), from one power
 * snapshot. Pure; the Controller screen and Jade show it.
 *
 * @param kind      what is wrong, or {@link Kind#NONE}
 * @param input     energy received per tick (average)
 * @param demand    energy wanted per tick ({@link Kind#OVER_CAPACITY}, {@link Kind#SHORTAGE}: the
 *                  last tick's; {@link Kind#DRAINING}: the average)
 * @param ticksLeft {@link Kind#DRAINING} only: ticks until the pool is empty at this rate
 */
public record PowerWarning(Kind kind, long input, long demand, long ticksLeft) {

    public enum Kind {
        NONE,
        /** It wants more per tick than the pool holds: no input can keep up (add UPS capacity). */
        OVER_CAPACITY,
        /** Racks are off (or the whole network is) for lack of energy. */
        SHORTAGE,
        /** Everything runs, but more goes out than comes in: the pool is emptying. */
        DRAINING
    }

    public static final PowerWarning NONE = new PowerWarning(Kind.NONE, 0, 0, 0);

    public static <P> PowerWarning of(PowerSnapshot<P> s) {
        long demand = s.demand();
        if (demand <= 0) {
            return NONE;
        }
        if (demand > s.capacity()) {
            return new PowerWarning(Kind.OVER_CAPACITY, s.inputRate(), demand, 0);
        }
        if (!s.online() || s.draw() < demand) {
            return new PowerWarning(Kind.SHORTAGE, s.inputRate(), demand, 0);
        }
        long deficit = s.demandRate() - s.inputRate();
        // A full pool only takes in what was drawn, so input and draw match there: not draining. The
        // pool sits below full by about one tick's draw, so "full" leaves room for two.
        if (deficit > 0 && s.stored() < s.capacity() - 2 * Math.max(demand, s.demandRate())) {
            return new PowerWarning(Kind.DRAINING, s.inputRate(), s.demandRate(), s.stored() / deficit);
        }
        return NONE;
    }
}
