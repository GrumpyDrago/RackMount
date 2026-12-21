package dev.rackmount.content.blockentity;

import dev.rackmount.config.RackmountConfig;
import dev.rackmount.content.RackmountBlockEntities;
import dev.rackmount.content.item.EncodedPatternItem;
import dev.rackmount.crafting.EncodedPattern;
import dev.rackmount.world.NetworkManager;
import java.util.ArrayList;
import java.util.Arrays;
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
 * A Pattern Rack (DESIGN.md §3.1, §9.1): up to {@value #SLOTS} Encoded Patterns the network can
 * craft with while the rack is powered. Its pattern priority decides between patterns for the same
 * item. Main thread only; never ticks.
 */
public final class PatternRackBlockEntity extends RackBlockEntity {

    /** Slot count; fixed because the rack screen is laid out for it. */
    public static final int SLOTS = 9;
    public static final int MIN_PATTERN_PRIORITY = -99;
    public static final int MAX_PATTERN_PRIORITY = 99;

    private final ModuleSlots slots;
    private int patternPriority;

    @SuppressWarnings("unchecked")
    public PatternRackBlockEntity(BlockPos pos, BlockState state) {
        super(RackmountBlockEntities.PATTERN_RACK.get(), pos, state, false);
        Predicate<ItemStack>[] accepts = new Predicate[SLOTS];
        Arrays.fill(accepts, (Predicate<ItemStack>) s -> EncodedPatternItem.pattern(s).isPresent());
        slots = new ModuleSlots(this, slot -> changed(), accepts);
    }

    @Override
    public long draw() {
        return RackmountConfig.PATTERN_RACK_IDLE.get();
    }

    @Override
    public int ports() {
        return RackmountConfig.PATTERN_RACK_PORTS.get();
    }

    public Container slots() {
        return slots;
    }

    /** The valid patterns, with their slot. */
    public List<EncodedPattern> patterns() {
        List<EncodedPattern> out = new ArrayList<>();
        for (ItemStack s : slots.stacks()) {
            EncodedPatternItem.pattern(s).ifPresent(out::add);
        }
        return out;
    }

    public int patternPriority() {
        return patternPriority;
    }

    public void setPatternPriority(int priority) {
        patternPriority = Math.clamp(priority, MIN_PATTERN_PRIORITY, MAX_PATTERN_PRIORITY);
        setChanged();
        changed();
    }

    public List<ItemStack> removeAll() {
        return slots.removeAll();
    }

    /** One byte per bay: 0 empty, 1 a pattern (Phase 23). */
    @Override
    protected byte[] visualState() {
        byte[] out = new byte[SLOTS];
        for (int i = 0; i < SLOTS; i++) {
            out[i] = (byte) (slots.getItem(i).isEmpty() ? 0 : 1);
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
        slots.save(tag, "patterns", registries);
        tag.putInt("pattern_priority", patternPriority);
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        slots.load(tag, "patterns", registries);
        patternPriority = Math.clamp(tag.getInt("pattern_priority"), MIN_PATTERN_PRIORITY, MAX_PATTERN_PRIORITY);
    }
}
