package dev.rackmount.core.power;

import java.util.Set;

/**
 * Immutable view of a network's power, published by its thread for the main thread (CLAUDE.md
 * rule 2).
 *
 * @param version  changes whenever {@code online} or {@code powered} changes
 * @param online   whether the infrastructure has power
 * @param stored   energy in the pool
 * @param capacity pool capacity
 * @param received total energy ever handed to the network (lets the main thread see what is
 *                 still in flight)
 * @param wasted   total energy lost to overflow or removed capacity
 * @param draw     energy taken in the last tick
 * @param demand   what the infrastructure and every rack with a port wanted to draw in the last
 *                 tick, also the racks it could not pay
 * @param inputRate  energy received per tick, averaged over the last ticks (DESIGN.md §6.5)
 * @param demandRate {@code demand} averaged the same way
 * @param powered  racks running
 * @param tick     last network tick run
 */
public record PowerSnapshot<P>(long version, boolean online, long stored, long capacity, long received, long wasted,
                               long draw, long demand, long inputRate, long demandRate, Set<P> powered, long tick) {

    public PowerSnapshot {
        powered = Set.copyOf(powered);
    }

    public boolean isPowered(P id) {
        return online && powered.contains(id);
    }

    /** Space left, never negative (the pool may be over capacity, see {@link NetworkPower}). */
    public long free() {
        return Math.max(0, capacity - stored);
    }
}
