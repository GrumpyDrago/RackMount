package dev.rackmount.core.storage;

/** Stand-in for ItemKey/FluidKey in core tests. */
record TestKey(String name) {
    @Override
    public String toString() {
        return name;
    }
}
