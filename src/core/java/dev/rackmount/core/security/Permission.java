package dev.rackmount.core.security;

/** What an Access Card allows on a secured network (DESIGN.md §10). */
public enum Permission {
    /** Open Terminals and the Controller screen, see contents. */
    VIEW,
    /** Put items and fluids into storage. */
    INSERT,
    /** Take items and fluids out of storage. */
    EXTRACT,
    /** Request crafting jobs (Phase 9). */
    CRAFT,
    /** Change groups, rack settings and rack contents (servers, slots, export settings). */
    CONFIGURE,
    /** Blocks this player places join the network. */
    BUILD;

    /** Bit of this permission in a {@link #mask}. */
    public int bit() {
        return 1 << ordinal();
    }

    public static int mask(Permission... permissions) {
        int m = 0;
        for (Permission p : permissions) {
            m |= p.bit();
        }
        return m;
    }

    /** Every permission. */
    public static final int ALL = (1 << values().length) - 1;
}
