package dev.rackmount.content.blockentity;

import dev.rackmount.config.RackmountConfig;
import dev.rackmount.content.RackmountBlockEntities;
import dev.rackmount.content.block.CableBlock;
import dev.rackmount.content.block.CableSide;
import dev.rackmount.content.block.RackStatus;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.state.BlockState;

/**
 * A cable carrying Interface Adapters (DESIGN.md §3.1, §14.3): one {@link InterfaceAdapter} per side
 * whose {@link CableSide} is {@link CableSide#ADAPTER}. Cables without adapters have no block entity.
 *
 * <p>For the network the whole block is one rack: it uses {@code interfaceAdapterPorts} ports and
 * draws {@code interfaceAdapterIdle} per adapter, and shares one priority, Critical flag and status.
 * The block state says which sides have an adapter; this holds their contents and settings. Main
 * thread only; never ticks (CLAUDE.md rule 4).
 */
public final class CableBlockEntity extends RackBlockEntity {

    private final InterfaceAdapter[] adapters = new InterfaceAdapter[6];
    /** Shown in Jade and messages; adapters work only while ONLINE (cables have no status texture). */
    private RackStatus status = RackStatus.OFFLINE;

    public CableBlockEntity(BlockPos pos, BlockState state) {
        super(RackmountBlockEntities.CABLE.get(), pos, state, false);
    }

    /** The adapter on {@code side}, or null if that side has none. */
    public InterfaceAdapter adapter(Direction side) {
        if (side == null || !(getBlockState().getBlock() instanceof CableBlock)
                || getBlockState().getValue(CableBlock.side(side)) != CableSide.ADAPTER) {
            return null;
        }
        InterfaceAdapter a = adapters[side.ordinal()];
        if (a == null) {
            a = new InterfaceAdapter(this, side); // the state says there is one: it starts empty
            adapters[side.ordinal()] = a;
        }
        return a;
    }

    /** The adapters present, in direction order. */
    public List<InterfaceAdapter> adapters() {
        List<InterfaceAdapter> out = new ArrayList<>();
        for (Direction d : Direction.values()) {
            InterfaceAdapter a = adapter(d);
            if (a != null) {
                out.add(a);
            }
        }
        return out;
    }

    /** Forgets the adapter on {@code side} (its contents were taken out by the caller). */
    public void forget(Direction side) {
        adapters[side.ordinal()] = null;
        setChanged();
    }

    public RackStatus status() {
        return status;
    }

    /** Main thread, from the network manager. */
    public void setStatus(RackStatus status) {
        if (this.status != status) {
            this.status = status;
            setChanged();
        }
    }

    @Override
    public long draw() {
        return RackmountConfig.INTERFACE_ADAPTER_IDLE.get() * adapters().size();
    }

    @Override
    public int ports() {
        return RackmountConfig.INTERFACE_ADAPTER_PORTS.get() * adapters().size();
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        CompoundTag sides = new CompoundTag();
        for (InterfaceAdapter a : adapters) {
            if (a == null) {
                continue;
            }
            CompoundTag t = new CompoundTag();
            a.save(t, registries);
            sides.put(a.facing().getSerializedName(), t);
        }
        tag.put("adapters", sides);
        tag.putString("status", status.getSerializedName());
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        CompoundTag sides = tag.getCompound("adapters");
        for (Direction d : Direction.values()) {
            adapters[d.ordinal()] = null;
            if (sides.contains(d.getSerializedName())) {
                InterfaceAdapter a = new InterfaceAdapter(this, d);
                a.load(sides.getCompound(d.getSerializedName()), registries);
                adapters[d.ordinal()] = a; // kept even if the state disagrees: never silently dropped
            }
        }
        for (RackStatus s : RackStatus.values()) {
            if (s.getSerializedName().equals(tag.getString("status"))) {
                status = s;
            }
        }
    }
}
