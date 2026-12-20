package dev.rackmount.content.blockentity;

/** What a Storage Rack slot shows (DESIGN.md §8.2). Display only; never saved. */
public enum ServerSlotState {
    /** No server in the slot. */
    EMPTY,
    /** The rack is not part of a running network. */
    OFFLINE,
    /** Mounted: its contents are in the network (accessible while the rack has power). */
    MOUNTED,
    /** Its contents are on their way back from where it was before; mounts in a moment. */
    WAITING,
    /** Another rack has a server with the same id (e.g. a creative copy), or the id is of the other kind. Inert. */
    CONFLICT;

    private static final ServerSlotState[] VALUES = values();

    public static ServerSlotState byId(int id) {
        return id >= 0 && id < VALUES.length ? VALUES[id] : EMPTY;
    }
}
