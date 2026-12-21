package dev.rackmount.content.blockentity;

import dev.rackmount.config.RackmountConfig;
import dev.rackmount.content.RackmountBlockEntities;
import dev.rackmount.content.item.ComputeModuleItem;
import dev.rackmount.world.NetworkManager;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;

/**
 * A Compute Rack (DESIGN.md §3.1, §9.2): {@value #MEMORY_SLOTS} Memory Module slots and
 * {@value #COPROCESSOR_SLOTS} Co-processor slots. A job runs on one Compute Rack: it needs a free
 * job slot (Co-processors add up) and at least its size in memory (Memory Modules add up). Draws
 * {@code computeJobDraw} more per job it runs. Main thread only; never ticks.
 */
public final class ComputeRackBlockEntity extends RackBlockEntity {

    /** Slot layout; fixed because the rack screen is laid out for it. Memory first. */
    public static final int MEMORY_SLOTS = 4;
    public static final int COPROCESSOR_SLOTS = 4;
    public static final int SLOTS = MEMORY_SLOTS + COPROCESSOR_SLOTS;

    private final ModuleSlots slots;
    /** Jobs running here; set by the network manager, not saved (jobs pick a rack again on load). */
    private int runningJobs;

    @SuppressWarnings("unchecked")
    public ComputeRackBlockEntity(BlockPos pos, BlockState state) {
        super(RackmountBlockEntities.COMPUTE_RACK.get(), pos, state, false);
        Predicate<ItemStack>[] accepts = new Predicate[SLOTS];
        for (int i = 0; i < SLOTS; i++) {
            ComputeModuleItem.Kind kind = i < MEMORY_SLOTS ? ComputeModuleItem.Kind.MEMORY : ComputeModuleItem.Kind.COPROCESSOR;
            accepts[i] = s -> s.getItem() instanceof ComputeModuleItem m && m.kind() == kind;
        }
        slots = new ModuleSlots(this, slot -> changed(), accepts);
    }

    @Override
    public long draw() {
        return RackmountConfig.COMPUTE_RACK_IDLE.get() + RackmountConfig.COMPUTE_JOB_DRAW.get() * runningJobs;
    }

    @Override
    public int ports() {
        return RackmountConfig.COMPUTE_RACK_PORTS.get();
    }

    public Container slots() {
        return slots;
    }

    /** Items in flight one job here may have. */
    public long memory() {
        long sum = 0;
        for (ItemStack s : slots.stacks()) {
            if (s.getItem() instanceof ComputeModuleItem m && m.kind() == ComputeModuleItem.Kind.MEMORY) {
                sum += m.value();
            }
        }
        return sum;
    }

    /** Jobs that may run here at once. */
    public int parallel() {
        long sum = 0;
        for (ItemStack s : slots.stacks()) {
            if (s.getItem() instanceof ComputeModuleItem m && m.kind() == ComputeModuleItem.Kind.COPROCESSOR) {
                sum += m.value();
            }
        }
        return (int) Math.min(Integer.MAX_VALUE, sum);
    }

    public int runningJobs() {
        return runningJobs;
    }

    /** Set by the network manager (it draws more per job). */
    public void setRunningJobs(int jobs) {
        if (jobs != runningJobs) {
            runningJobs = jobs;
            syncVisual(); // modules blink while a job runs here
            if (level instanceof ServerLevel serverLevel) {
                NetworkManager.get(serverLevel).markPowerDirty(worldPosition);
            }
        }
    }

    public List<ItemStack> removeAll() {
        return slots.removeAll();
    }

    /** One byte per bay: 0 empty, 1 a module, 2 a module while a job runs here (Phase 23). */
    @Override
    protected byte[] visualState() {
        byte[] out = new byte[SLOTS];
        for (int i = 0; i < SLOTS; i++) {
            out[i] = (byte) (slots.getItem(i).isEmpty() ? 0 : runningJobs > 0 ? 2 : 1);
        }
        return out;
    }

    private void changed() {
        syncVisual();
        if (level instanceof ServerLevel serverLevel) {
            NetworkManager.get(serverLevel).markCraftingDirty(worldPosition);
        }
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        slots.save(tag, "modules", registries);
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        slots.load(tag, "modules", registries);
    }
}
