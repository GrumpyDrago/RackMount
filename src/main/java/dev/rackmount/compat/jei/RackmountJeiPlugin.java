package dev.rackmount.compat.jei;

import dev.rackmount.Rackmount;
import dev.rackmount.client.InterfaceAdapterScreen;
import dev.rackmount.client.RecipeTransfer;
import dev.rackmount.client.TerminalScreen;
import dev.rackmount.content.RackmountItems;
import dev.rackmount.content.RackmountMenus;
import dev.rackmount.content.item.MachineServerItem;
import dev.rackmount.content.menu.TerminalMenu;
import dev.rackmount.storage.ChemicalBridge;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import mezz.jei.api.IModPlugin;
import mezz.jei.api.JeiPlugin;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.gui.builder.IClickableIngredientFactory;
import mezz.jei.api.gui.handlers.IGhostIngredientHandler;
import mezz.jei.api.gui.handlers.IGuiContainerHandler;
import mezz.jei.api.gui.ingredient.IRecipeSlotView;
import mezz.jei.api.gui.ingredient.IRecipeSlotsView;
import mezz.jei.api.ingredients.ITypedIngredient;
import mezz.jei.api.ingredients.subtypes.ISubtypeInterpreter;
import mezz.jei.api.ingredients.subtypes.UidContext;
import mezz.jei.api.neoforge.NeoForgeTypes;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.recipe.RecipeType;
import mezz.jei.api.recipe.category.IRecipeCategory;
import mezz.jei.api.recipe.transfer.IRecipeTransferError;
import mezz.jei.api.recipe.transfer.IRecipeTransferHandlerHelper;
import mezz.jei.api.recipe.transfer.IUniversalRecipeTransferHandler;
import mezz.jei.api.registration.IGuiHandlerRegistration;
import mezz.jei.api.registration.IRecipeTransferRegistration;
import mezz.jei.api.registration.ISubtypeRegistration;
import mezz.jei.api.runtime.IClickableIngredient;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.fluids.FluidStack;
import org.jetbrains.annotations.Nullable;

/**
 * JEI support (DESIGN.md §12). Found by JEI's annotation scan, so it is class-loaded only with JEI
 * (CLAUDE.md rule 7):
 * <ul>
 *   <li>the "+" button of any recipe moves it into a Pattern Terminal's encoder (crafting or
 *       processing, the server type picked by recipe type or machine);</li>
 *   <li>ingredients drag onto encoder inputs and Interface Adapter export filters;</li>
 *   <li>R / U work on the Terminal's network grid;</li>
 *   <li>each Machine Server type is its own entry; Chemical Storage Servers are hidden without Mekanism.</li>
 * </ul>
 */
@JeiPlugin
public final class RackmountJeiPlugin implements IModPlugin {

    private static final ResourceLocation UID = ResourceLocation.fromNamespaceAndPath(Rackmount.MOD_ID, "jei");

    private static IJeiRuntime runtime;

    @Override
    public ResourceLocation getPluginUid() {
        return UID;
    }

    @Override
    public void registerItemSubtypes(ISubtypeRegistration registration) {
        registration.registerSubtypeInterpreter(RackmountItems.MACHINE_SERVER.get(), new ISubtypeInterpreter<>() {
            @Override
            public @Nullable Object getSubtypeData(ItemStack stack, UidContext context) {
                return MachineServerItem.typeId(stack).orElse(null);
            }

            @Override
            @SuppressWarnings("removal")
            public String getLegacyStringSubtypeInfo(ItemStack stack, UidContext context) {
                return MachineServerItem.typeId(stack).map(ResourceLocation::toString).orElse("");
            }
        });
    }

    @Override
    public void registerRecipeTransferHandlers(IRecipeTransferRegistration registration) {
        registration.addUniversalRecipeTransferHandler(new PatternTransfer(registration.getTransferHelper()));
    }

    @Override
    public void registerGuiHandlers(IGuiHandlerRegistration registration) {
        registration.addGuiContainerHandler(TerminalScreen.class, new IGuiContainerHandler<TerminalScreen>() {
            @Override
            public Optional<? extends IClickableIngredient<?>> getClickableIngredientUnderMouse(
                    IClickableIngredientFactory builder, TerminalScreen screen, double mouseX, double mouseY) {
                return screen.hovered(mouseX, mouseY).flatMap(h -> clickable(builder, h));
            }
        });
        registration.addGhostIngredientHandler(TerminalScreen.class, new Ghosts<>());
        registration.addGhostIngredientHandler(InterfaceAdapterScreen.class, new Ghosts<>());
    }

    private static Optional<? extends IClickableIngredient<?>> clickable(IClickableIngredientFactory builder,
                                                                        TerminalScreen.Hovered h) {
        if (h.ingredient() instanceof ItemStack stack) {
            return builder.createBuilder(stack).buildWithArea(h.x(), h.y(), 16, 16);
        }
        if (h.ingredient() instanceof FluidStack fluid) {
            return builder.createBuilder(NeoForgeTypes.FLUID_STACK, fluid).buildWithArea(h.x(), h.y(), 16, 16);
        }
        return Optional.empty();
    }

    @Override
    public void onRuntimeAvailable(IJeiRuntime jeiRuntime) {
        runtime = jeiRuntime;
        if (!ChemicalBridge.get().present()) {
            List<ItemStack> hidden = new ArrayList<>();
            RackmountItems.chemicalServers().forEach(item -> hidden.add(new ItemStack(item)));
            jeiRuntime.getIngredientManager().removeIngredientsAtRuntime(VanillaTypes.ITEM_STACK, hidden);
        }
    }

    @Override
    public void onRuntimeUnavailable() {
        runtime = null;
    }

    // ---- pattern transfer ------------------------------------------------------------------------

    /** The "+" button on any recipe while a Pattern Terminal is open. */
    private static final class PatternTransfer implements IUniversalRecipeTransferHandler<TerminalMenu> {
        private final IRecipeTransferHandlerHelper helper;

        PatternTransfer(IRecipeTransferHandlerHelper helper) {
            this.helper = helper;
        }

        @Override
        public Class<? extends TerminalMenu> getContainerClass() {
            return TerminalMenu.class;
        }

        @Override
        public Optional<MenuType<TerminalMenu>> getMenuType() {
            return Optional.of(RackmountMenus.PATTERN_TERMINAL.get());
        }

        @Override
        public @Nullable IRecipeTransferError transferRecipe(TerminalMenu menu, Object recipe, IRecipeSlotsView slots,
                                                             Player player, boolean maxTransfer, boolean doTransfer) {
            if (!menu.patterns()) {
                return helper.createInternalError();
            }
            boolean crafting = RecipeTransfer.isCrafting(recipe);
            Optional<ResourceLocation> recipeType = RecipeTransfer.recipeType(recipe);
            List<ResourceLocation> machines = crafting || RecipeTransfer.typeSettles(recipeType) ? List.of() : machines(recipe);
            List<List<ItemStack>> inputs = new ArrayList<>();
            for (IRecipeSlotView slot : slots.getSlotViews(RecipeIngredientRole.INPUT)) {
                List<ItemStack> alternatives = slot.getItemStacks().toList();
                if (crafting || !alternatives.isEmpty()) {
                    inputs.add(alternatives); // crafting keeps empty grid slots in place
                }
            }
            Optional<Component> problem = RecipeTransfer.problem(crafting, recipeType, machines, inputs);
            if (problem.isPresent()) {
                return helper.createUserErrorWithTooltip(problem.get());
            }
            if (doTransfer) {
                List<ItemStack> outputs = new ArrayList<>();
                for (IRecipeSlotView slot : slots.getSlotViews(RecipeIngredientRole.OUTPUT)) {
                    slot.getDisplayedItemStack().ifPresent(outputs::add);
                }
                RecipeTransfer.send(menu, crafting, recipeType, machines, inputs, outputs);
            }
            return null;
        }
    }

    /** The recipe's catalysts (as item ids), found through the category showing it. */
    private static List<ResourceLocation> machines(Object recipe) {
        IJeiRuntime rt = runtime;
        if (rt == null) {
            return List.of();
        }
        List<ResourceLocation> out = new ArrayList<>();
        rt.getRecipeManager().createRecipeCategoryLookup().get()
                .map(IRecipeCategory::getRecipeType)
                .filter(type -> type.getRecipeClass().isInstance(recipe) && shows(rt, type, recipe))
                .forEach(type -> rt.getRecipeManager().createRecipeCatalystLookup(type).get()
                        .map(ITypedIngredient::getItemStack).flatMap(Optional::stream)
                        .forEach(stack -> out.add(BuiltInRegistries.ITEM.getKey(stack.getItem()))));
        return out;
    }

    private static <R> boolean shows(IJeiRuntime rt, RecipeType<R> type, Object recipe) {
        return rt.getRecipeManager().createRecipeLookup(type).includeHidden().get().anyMatch(r -> r == recipe);
    }

    // ---- ghost slots ---------------------------------------------------------------------------

    /** Items (and fluids, as their bucket) drop onto ghost slots. */
    private static final class Ghosts<S extends AbstractContainerScreen<?>> implements IGhostIngredientHandler<S> {
        @Override
        public <I> List<Target<I>> getTargetsTyped(S screen, ITypedIngredient<I> ingredient, boolean doStart) {
            ItemStack ghost = RecipeTransfer.ghostFor(ingredient.getIngredient());
            if (ghost.isEmpty()) {
                return List.of();
            }
            List<Target<I>> targets = new ArrayList<>();
            for (int index : RecipeTransfer.ghostSlots(screen.getMenu())) {
                Slot slot = screen.getMenu().slots.get(index);
                Rect2i area = new Rect2i(screen.getGuiLeft() + slot.x, screen.getGuiTop() + slot.y, 16, 16);
                targets.add(new Target<>() {
                    @Override
                    public Rect2i getArea() {
                        return area;
                    }

                    @Override
                    public void accept(I dropped) {
                        RecipeTransfer.setGhost(screen.getMenu(), index, RecipeTransfer.ghostFor(dropped));
                    }
                });
            }
            return targets;
        }

        @Override
        public void onComplete() {
        }
    }
}
