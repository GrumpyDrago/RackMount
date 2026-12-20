package dev.rackmount.core.network;

/** What a network block is, as far as topology and ports care (DESIGN.md §3.1). */
public enum NodeKind {
    /** Defines the network. Exactly one per working network. */
    CONTROLLER,
    /** Carries data and power. */
    CABLE,
    /** Adds ports (DESIGN.md §5). */
    SWITCH_RACK,
    /** Any other rack; may consume ports. */
    RACK
}
