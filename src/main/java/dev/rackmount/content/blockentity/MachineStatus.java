package dev.rackmount.content.blockentity;

/** What a Machine Rack's screen shows. Network states first, then why a rack has no work. */
public enum MachineStatus {
    RUNNING,
    IDLE,
    SLEEPING,
    WAKING,
    NO_POWER,
    /** Not part of a running network. */
    OFFLINE,
    NO_SERVER,
    UNKNOWN_TYPE,
    /** Inputs make no recipe (or no stonecutter output is chosen). */
    NO_RECIPE,
    /** A recipe, but the outputs have no room. */
    OUTPUT_FULL,
    /** In a group that is not valid (mixed types, cycle, too large): stopped until fixed. */
    BAD_GROUP,
    /** Lent to a crafting job: running its batch (DESIGN.md §9.3). */
    CRAFTING,
    /** The recipe takes a chemical the rack's tank does not have enough of (DESIGN.md §12). */
    NO_CHEMICAL,
    /** The recipe takes a fluid the rack's fluid tank does not have enough of (DESIGN.md §7.3). */
    NO_FLUID,
    /** The machine's tools (the Slice'n'Splice's axe and shears) are missing or worn out (Phase 22). */
    NO_TOOLS;

    public String key() {
        return name().toLowerCase(java.util.Locale.ROOT);
    }

    public static MachineStatus byId(int id) {
        MachineStatus[] all = values();
        return id >= 0 && id < all.length ? all[id] : OFFLINE;
    }
}
