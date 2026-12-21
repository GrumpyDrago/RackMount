package dev.rackmount.content;

import dev.rackmount.Rackmount;
import dev.rackmount.crafting.StorageServerUpgradeRecipe;
import java.util.function.Supplier;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.neoforged.neoforge.registries.DeferredRegister;

/** Rackmount's recipe serializers. */
public final class RackmountRecipes {

    public static final DeferredRegister<RecipeSerializer<?>> SERIALIZERS =
            DeferredRegister.create(Registries.RECIPE_SERIALIZER, Rackmount.MOD_ID);

    /** A Storage Server one tier up that keeps the old one's ID and contents (DESIGN.md §8.2). */
    public static final Supplier<RecipeSerializer<StorageServerUpgradeRecipe>> STORAGE_SERVER_UPGRADE =
            SERIALIZERS.register("storage_server_upgrade", StorageServerUpgradeRecipe.Serializer::new);

    private RackmountRecipes() {
    }
}
