package dev.rackmount.crafting;

import com.mojang.serialization.MapCodec;
import dev.rackmount.content.RackmountRecipes;
import dev.rackmount.content.item.StorageServerItem;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.ShapedRecipePattern;

/**
 * A Storage Server one tier up from the one in the grid (DESIGN.md §8.2): a shaped recipe whose result
 * keeps the old server's data components, above all its storage ID, so the contents (kept in world
 * save data under that ID, CLAUDE.md rule 6) come along and the new tier's capacity applies when it
 * mounts. The old server is used up, so the ID stays on one item. A blank server makes a blank one.
 * It is a {@link ShapedRecipe}, so recipe viewers show it as one.
 */
public final class StorageServerUpgradeRecipe extends ShapedRecipe {

    public StorageServerUpgradeRecipe(String group, CraftingBookCategory category, ShapedRecipePattern pattern,
                                      ItemStack result, boolean showNotification) {
        super(group, category, pattern, result, showNotification);
    }

    private static StorageServerUpgradeRecipe of(ShapedRecipe r) {
        return r instanceof StorageServerUpgradeRecipe u ? u
                : new StorageServerUpgradeRecipe(r.getGroup(), r.category(), r.pattern, r.getResultItem(RegistryAccess.EMPTY),
                r.showNotification());
    }

    @Override
    public ItemStack assemble(CraftingInput input, HolderLookup.Provider registries) {
        ItemStack result = super.assemble(input, registries);
        for (int i = 0; i < input.size(); i++) {
            ItemStack old = input.getItem(i);
            if (old.getItem() instanceof StorageServerItem) {
                return old.transmuteCopy(result.getItem(), result.getCount()); // ID, name and all
            }
        }
        return result;
    }

    @Override
    public RecipeSerializer<?> getSerializer() {
        return RackmountRecipes.STORAGE_SERVER_UPGRADE.get();
    }

    /** The shaped recipe format, unchanged. */
    public static final class Serializer implements RecipeSerializer<StorageServerUpgradeRecipe> {
        private static final MapCodec<StorageServerUpgradeRecipe> CODEC =
                ShapedRecipe.Serializer.CODEC.xmap(StorageServerUpgradeRecipe::of, r -> r);
        private static final StreamCodec<RegistryFriendlyByteBuf, StorageServerUpgradeRecipe> STREAM_CODEC =
                ShapedRecipe.Serializer.STREAM_CODEC.map(StorageServerUpgradeRecipe::of, r -> r);

        @Override
        public MapCodec<StorageServerUpgradeRecipe> codec() {
            return CODEC;
        }

        @Override
        public StreamCodec<RegistryFriendlyByteBuf, StorageServerUpgradeRecipe> streamCodec() {
            return STREAM_CODEC;
        }
    }
}
