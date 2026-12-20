package dev.rackmount.processing;

import dev.rackmount.data.ServerType;
import dev.rackmount.storage.ItemKey;
import java.util.List;
import java.util.Optional;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/**
 * Adapts one kind of recipe for Machine Racks (DESIGN.md §7.3). Main thread only (CLAUDE.md rule 1):
 * it reads the level's recipe manager. The network thread only ever sees the result's duration and
 * a token.
 */
public interface MachineHandler {

    /** One input the operation takes: {@code count} of exactly {@code key}. */
    record Need(ItemKey key, int count) {
    }

    /**
     * One operation a rack can run.
     *
     * @param token    identifies recipe and inputs (progress survives while it stays the same)
     * @param needs    what one operation takes
     * @param outputs  what one operation gives (copies are handed out)
     * @param duration ticks per operation at speed 1
     */
    record Operation(long token, List<Need> needs, List<ItemStack> outputs, int duration) {
        public Operation {
            needs = List.copyOf(needs);
            outputs = outputs.stream().map(ItemStack::copy).toList();
            duration = Math.max(1, duration);
        }
    }

    /**
     * The operation for these input slots (in the rack's order), or empty.
     *
     * @param selected the output chosen in the rack screen (stonecutter), or null
     */
    Optional<Operation> resolve(ServerType type, List<ItemStack> inputs, Item selected, ServerLevel level);

    /**
     * The input slot {@code stack} should go to in a rack of this type when a Chain routes it there
     * ({@code -1}: any slot), or empty if such a rack cannot use it.
     */
    Optional<Integer> slotFor(ServerType type, ItemStack stack, Item selected, ServerLevel level);

    /** Outputs a player can choose between for these inputs (stonecutter); empty if there is no choice. */
    default List<ItemStack> choices(ServerType type, List<ItemStack> inputs, ServerLevel level) {
        return List.of();
    }

    /** Whether {@code "ticks_per_operation": "recipe"} works (the recipes have a duration). */
    boolean hasRecipeTime();

    /** Ticks per operation: the type's, or the recipe's when the type says "recipe". */
    static int duration(ServerType type, int recipeTime) {
        return type.ticksPerOperation() == ServerType.RECIPE_TIME ? recipeTime : type.ticksPerOperation();
    }
}
