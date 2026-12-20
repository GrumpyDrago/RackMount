package dev.rackmount.client;

import dev.rackmount.content.menu.GhostMenu;
import dev.rackmount.content.menu.TerminalMenu;
import dev.rackmount.data.ServerTypes;
import dev.rackmount.packet.GhostSlotPayload;
import dev.rackmount.packet.PatternTransferPayload;
import dev.rackmount.processing.MachineHandlers;
import dev.rackmount.storage.ItemKey;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * What the JEI and EMI plugins share (DESIGN.md §12): turning a viewer's recipe into a pattern
 * transfer, and a dragged ingredient into a ghost slot. Needs no viewer class.
 */
public final class RecipeTransfer {

    private RecipeTransfer() {
    }

    /** The recipe's type id, if the viewer's recipe is a vanilla recipe holder. */
    public static Optional<ResourceLocation> recipeType(Object recipe) {
        if (recipe instanceof RecipeHolder<?> holder) {
            return Optional.ofNullable(BuiltInRegistries.RECIPE_TYPE.getKey(holder.value().getType()));
        }
        return Optional.empty();
    }

    public static boolean isCrafting(Object recipe) {
        return recipe instanceof RecipeHolder<?> holder && holder.value() instanceof CraftingRecipe;
    }

    /**
     * Why the recipe cannot be encoded here, or empty if it can: a crafting recipe needs a crafting
     * server type, a processing one a server type for its recipe type or machine.
     */
    public static Optional<Component> problem(boolean crafting, Optional<ResourceLocation> recipeType,
                                              List<ResourceLocation> machines, List<List<ItemStack>> inputs) {
        if (inputs.stream().allMatch(List::isEmpty)) {
            return Optional.of(Component.translatable("gui.rackmount.transfer.no_items"));
        }
        if (crafting) {
            boolean any = ServerTypes.client().values().stream().anyMatch(t -> t.handler().equals(MachineHandlers.CRAFTING));
            return any ? Optional.empty() : Optional.of(Component.translatable("message.rackmount.pattern.no_type"));
        }
        return TerminalMenu.typesFor(ServerTypes.client(), recipeType, machines).isEmpty()
                ? Optional.of(Component.translatable("message.rackmount.pattern.no_type")) : Optional.empty();
    }

    /** True if the recipe type alone names a server type (no need to ask the viewer for machines). */
    public static boolean typeSettles(Optional<ResourceLocation> recipeType) {
        return recipeType.isPresent() && !TerminalMenu.typesFor(ServerTypes.client(), recipeType, List.of()).isEmpty();
    }

    /**
     * Sends the transfer: per input slot, the alternative the network has most of (the first if it
     * has none of any).
     */
    public static void send(TerminalMenu menu, boolean crafting, Optional<ResourceLocation> recipeType,
                            List<ResourceLocation> machines, List<List<ItemStack>> inputs, List<ItemStack> outputs) {
        List<ItemStack> picked = new ArrayList<>();
        for (List<ItemStack> alternatives : inputs) {
            if (picked.size() >= PatternTransferPayload.MAX_STACKS) {
                break;
            }
            picked.add(pick(menu, alternatives));
        }
        List<ItemStack> out = outputs.stream().filter(s -> !s.isEmpty()).limit(PatternTransferPayload.MAX_STACKS)
                .map(ItemStack::copy).toList();
        List<ResourceLocation> m = machines.stream().distinct().limit(PatternTransferPayload.MAX_MACHINES).toList();
        PacketDistributor.sendToServer(new PatternTransferPayload(menu.containerId, crafting, recipeType, m, picked, out));
    }

    /** The alternative the network has most of; the first if none is stored. */
    public static ItemStack pick(TerminalMenu menu, List<ItemStack> alternatives) {
        ItemStack best = ItemStack.EMPTY;
        long most = 0;
        for (ItemStack s : alternatives) {
            if (s.isEmpty()) {
                continue;
            }
            if (best.isEmpty()) {
                best = s;
            }
            long have = menu.items().getOrDefault(ItemKey.of(s), 0L);
            if (have > most) {
                most = have;
                best = s;
            }
        }
        return best.copy();
    }

    /** A dragged ingredient as a ghost item: an item as is, a fluid as its bucket; else empty. */
    public static ItemStack ghostFor(Object ingredient) {
        if (ingredient instanceof ItemStack stack) {
            return stack.copy();
        }
        if (ingredient instanceof FluidStack fluid && !fluid.isEmpty()) {
            return new ItemStack(fluid.getFluid().getBucket()); // empty (air) for a fluid without a bucket
        }
        return ItemStack.EMPTY;
    }

    /** Ghost slots of the open menu (menu indexes). */
    public static List<Integer> ghostSlots(AbstractContainerMenu menu) {
        List<Integer> out = new ArrayList<>();
        if (menu instanceof GhostMenu ghosts) {
            for (int i = 0; i < menu.slots.size(); i++) {
                if (ghosts.isGhostSlot(i)) {
                    out.add(i);
                }
            }
        }
        return out;
    }

    /** Asks the server to set a ghost slot; nothing for an empty stack or a non-ghost slot. */
    public static void setGhost(AbstractContainerMenu menu, int slot, ItemStack stack) {
        if (!stack.isEmpty() && menu instanceof GhostMenu ghosts && ghosts.isGhostSlot(slot)) {
            PacketDistributor.sendToServer(new GhostSlotPayload(menu.containerId, slot, stack.copy()));
        }
    }
}
