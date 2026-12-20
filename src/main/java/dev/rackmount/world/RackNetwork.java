package dev.rackmount.world;

import dev.rackmount.core.network.NetworkState;
import dev.rackmount.core.network.Topology;
import dev.rackmount.core.power.NetworkPower;
import dev.rackmount.core.processing.MachineLink;
import dev.rackmount.storage.ChemicalKey;
import dev.rackmount.storage.FluidKey;
import dev.rackmount.storage.ItemKey;
import net.minecraft.core.BlockPos;

/** A running network's state with Minecraft key and position types. Network thread only (CLAUDE.md rule 2). */
public final class RackNetwork extends NetworkState<ItemKey, FluidKey, ChemicalKey, BlockPos> {

    public RackNetwork(long id, Topology<BlockPos> topology, NetworkPower<BlockPos> power) {
        super(id, topology, power);
    }

    public RackNetwork(long id, Topology<BlockPos> topology, NetworkPower<BlockPos> power, MachineLink<BlockPos> machines) {
        super(id, topology, power, machines);
    }
}
