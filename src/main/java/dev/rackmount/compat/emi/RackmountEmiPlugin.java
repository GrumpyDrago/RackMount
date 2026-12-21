package dev.rackmount.compat.emi;

import dev.emi.emi.api.EmiApi;
import dev.emi.emi.api.EmiDragDropHandler;
import dev.emi.emi.api.EmiEntrypoint;
import dev.emi.emi.api.EmiPlugin;
import dev.emi.emi.api.EmiRegistry;
import dev.emi.emi.api.recipe.EmiCraftingRecipe;
import dev.emi.emi.api.recipe.EmiPlayerInventory;
import dev.emi.emi.api.recipe.EmiRecipe;
import dev.emi.emi.api.recipe.VanillaEmiRecipeCategories;
import dev.emi.emi.api.recipe.handler.EmiCraftContext;
import dev.emi.emi.api.recipe.handler.EmiRecipeHandler;
import dev.emi.emi.api.stack.Comparison;
import dev.emi.emi.api.stack.EmiIngredient;
import dev.emi.emi.api.stack.EmiStack;
import dev.emi.emi.api.stack.EmiStackInteraction;
import dev.rackmount.client.InterfaceAdapterScreen;
import dev.rackmount.client.RecipeTransfer;
import dev.rackmount.client.TerminalScreen;
import dev.rackmount.content.RackmountDataComponents;
import dev.rackmount.content.RackmountItems;
import dev.rackmount.content.RackmountMenus;
import dev.rackmount.content.menu.TerminalMenu;
import dev.rackmount.storage.ChemicalBridge;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.fluids.FluidStack;

/**
 * EMI support (DESIGN.md §12), the same features as the JEI plugin. Found by EMI's annotation scan,
 * so it is class-loaded only with EMI (CLAUDE.md rule 7).
 */
@EmiEntrypoint
public final class RackmountEmiPlugin implements EmiPlugin {

    @Override
    public void register(EmiRegistry registry) {
        registry.addRecipeHandler(RackmountMenus.PATTERN_TERMINAL.get(), new PatternTransfer());
        registry.addStackProvider(TerminalScreen.class, (screen, x, y) -> screen.hovered(x, y)
                .map(h -> stackOf(h.ingredient())).filter(s -> !s.isEmpty())
                .map(EmiStackInteraction::new).orElse(EmiStackInteraction.EMPTY));
        registry.addDragDropHandler(TerminalScreen.class, new Ghosts<>());
        registry.addDragDropHandler(InterfaceAdapterScreen.class, new Ghosts<>());
        // Each Machine Server type is its own entry.
        registry.setDefaultComparison(EmiStack.of(RackmountItems.MACHINE_SERVER.get()),
                Comparison.compareData(s -> s.get(RackmountDataComponents.SERVER_TYPE.get())));
        if (!ChemicalBridge.get().present()) {
            Set<Item> hidden = Set.copyOf(RackmountItems.chemicalServers());
            registry.removeEmiStacks(s -> hidden.contains(s.getItemStack().getItem()));
        }
    }

    private static EmiStack stackOf(Object ingredient) {
        if (ingredient instanceof ItemStack stack) {
            return EmiStack.of(stack);
        }
        if (ingredient instanceof FluidStack fluid) {
            return EmiStack.of(fluid.getFluid(), fluid.getComponentsPatch(), fluid.getAmount());
        }
        return EmiStack.EMPTY;
    }

    /** An ingredient's item alternatives, each with the ingredient's amount. */
    private static List<ItemStack> items(EmiIngredient ingredient) {
        List<ItemStack> out = new ArrayList<>();
        int count = (int) Math.max(1, Math.min(64, ingredient.getAmount()));
        for (EmiStack s : ingredient.getEmiStacks()) {
            ItemStack stack = s.getItemStack();
            if (!stack.isEmpty()) {
                out.add(stack.copyWithCount(count));
            }
        }
        return out;
    }

    // ---- pattern transfer ------------------------------------------------------------------------

    /** EMI's "+" (fill) button on any recipe while a Pattern Terminal is open. */
    private static final class PatternTransfer implements EmiRecipeHandler<TerminalMenu> {

        /** What the transfer would send. */
        private record Plan(boolean crafting, Optional<ResourceLocation> recipeType, List<ResourceLocation> machines,
                            List<List<ItemStack>> inputs, List<ItemStack> outputs) {
            Optional<Component> problem() {
                return RecipeTransfer.problem(crafting, recipeType, machines, inputs);
            }
        }

        private static Plan plan(EmiRecipe recipe) {
            boolean crafting = recipe instanceof EmiCraftingRecipe || recipe.getCategory() == VanillaEmiRecipeCategories.CRAFTING;
            Optional<ResourceLocation> recipeType = Optional.ofNullable(recipe.getBackingRecipe()).flatMap(RecipeTransfer::recipeType);
            List<ResourceLocation> machines = new ArrayList<>();
            if (!crafting && !RecipeTransfer.typeSettles(recipeType)) {
                for (EmiIngredient w : EmiApi.getRecipeManager().getWorkstations(recipe.getCategory())) {
                    for (EmiStack s : w.getEmiStacks()) {
                        ItemStack stack = s.getItemStack();
                        if (!stack.isEmpty()) {
                            machines.add(BuiltInRegistries.ITEM.getKey(stack.getItem()));
                        }
                    }
                }
            }
            List<List<ItemStack>> inputs = new ArrayList<>();
            for (EmiIngredient in : recipe.getInputs()) {
                List<ItemStack> alternatives = items(in);
                if (crafting || !alternatives.isEmpty()) {
                    inputs.add(alternatives); // crafting keeps empty grid slots in place
                }
            }
            List<ItemStack> outputs = new ArrayList<>();
            for (EmiStack out : recipe.getOutputs()) {
                if (!out.getItemStack().isEmpty()) {
                    outputs.add(out.getItemStack().copy());
                }
            }
            return new Plan(crafting, recipeType, machines, inputs, outputs);
        }

        @Override
        public EmiPlayerInventory getInventory(AbstractContainerScreen<TerminalMenu> screen) {
            return new EmiPlayerInventory(List.of()); // encoding takes no items
        }

        @Override
        public boolean supportsRecipe(EmiRecipe recipe) {
            return recipe.getInputs().stream().anyMatch(i -> !items(i).isEmpty());
        }

        @Override
        public boolean canCraft(EmiRecipe recipe, EmiCraftContext<TerminalMenu> context) {
            return context.getScreenHandler().patterns() && plan(recipe).problem().isEmpty();
        }

        @Override
        public List<ClientTooltipComponent> getTooltip(EmiRecipe recipe, EmiCraftContext<TerminalMenu> context) {
            return plan(recipe).problem()
                    .map(p -> List.of(ClientTooltipComponent.create(p.getVisualOrderText())))
                    .orElse(List.of());
        }

        @Override
        public boolean craft(EmiRecipe recipe, EmiCraftContext<TerminalMenu> context) {
            Plan plan = plan(recipe);
            if (!context.getScreenHandler().patterns() || plan.problem().isPresent()) {
                return false;
            }
            RecipeTransfer.send(context.getScreenHandler(), plan.crafting(), plan.recipeType(), plan.machines(),
                    plan.inputs(), plan.outputs());
            Minecraft.getInstance().setScreen(context.getScreen());
            return true;
        }
    }

    // ---- ghost slots ---------------------------------------------------------------------------

    /** Items (and fluids, as their bucket) drop onto ghost slots. */
    private static final class Ghosts<S extends AbstractContainerScreen<?>> implements EmiDragDropHandler<S> {
        @Override
        public boolean dropStack(S screen, EmiIngredient dragged, int x, int y) {
            ItemStack ghost = ghost(dragged);
            if (ghost.isEmpty()) {
                return false;
            }
            for (int index : RecipeTransfer.ghostSlots(screen.getMenu())) {
                Slot slot = screen.getMenu().slots.get(index);
                int sx = screen.getGuiLeft() + slot.x;
                int sy = screen.getGuiTop() + slot.y;
                if (x >= sx && x < sx + 16 && y >= sy && y < sy + 16) {
                    RecipeTransfer.setGhost(screen.getMenu(), index, ghost);
                    return true;
                }
            }
            return false;
        }

        @Override
        public void render(S screen, EmiIngredient dragged, GuiGraphics draw, int mouseX, int mouseY, float delta) {
            if (ghost(dragged).isEmpty()) {
                return;
            }
            for (int index : RecipeTransfer.ghostSlots(screen.getMenu())) {
                Slot slot = screen.getMenu().slots.get(index);
                int sx = screen.getGuiLeft() + slot.x;
                int sy = screen.getGuiTop() + slot.y;
                draw.fill(sx, sy, sx + 16, sy + 16, 0x8822BB33);
            }
        }

        private static ItemStack ghost(EmiIngredient dragged) {
            List<EmiStack> stacks = dragged.getEmiStacks();
            if (stacks.isEmpty()) {
                return ItemStack.EMPTY;
            }
            EmiStack first = stacks.get(0);
            ItemStack item = first.getItemStack();
            if (!item.isEmpty()) {
                return item.copyWithCount(1);
            }
            if (first.getKey() instanceof net.minecraft.world.level.material.Fluid fluid) {
                return RecipeTransfer.ghostFor(new FluidStack(fluid, 1_000));
            }
            return ItemStack.EMPTY;
        }
    }
}
