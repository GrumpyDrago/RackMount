package dev.rackmount.client;

import dev.rackmount.content.blockentity.MachineRackBlockEntity;
import dev.rackmount.content.blockentity.MachineStatus;
import dev.rackmount.content.menu.MachineRackMenu;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/**
 * The Machine Rack screen: server slot, inputs, a progress arrow, outputs, status, the sleep mode
 * button and, for servers that need one, the chosen output with previous/next buttons.
 */
public final class MachineRackScreen extends AbstractContainerScreen<MachineRackMenu> {

    private Button sleepButton;

    public MachineRackScreen(MachineRackMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        imageWidth = 176;
        imageHeight = 166;
        inventoryLabelY = imageHeight - 94;
    }

    @Override
    protected void init() {
        super.init();
        sleepButton = addRenderableWidget(Button.builder(sleepLabel(), b -> click(MachineRackMenu.BUTTON_SLEEP))
                .bounds(leftPos + 8, topPos + 60, 30, 14)
                .tooltip(net.minecraft.client.gui.components.Tooltip.create(
                        Component.translatable("gui.rackmount.machine.sleep.tooltip")))
                .build());
        addRenderableWidget(Button.builder(Component.literal("<"), b -> click(MachineRackMenu.BUTTON_PREVIOUS))
                .bounds(leftPos + 140, topPos + 44, 12, 14).build());
        addRenderableWidget(Button.builder(Component.literal(">"), b -> click(MachineRackMenu.BUTTON_NEXT))
                .bounds(leftPos + 156, topPos + 44, 12, 14).build());
    }

    private Component sleepLabel() {
        return Component.translatable(menu.autoSleep() ? "gui.rackmount.machine.auto_sleep" : "gui.rackmount.machine.always_ready");
    }

    private void click(int id) {
        minecraft.gameMode.handleInventoryButtonClick(menu.containerId, id);
    }

    @Override
    protected void containerTick() {
        super.containerTick();
        if (sleepButton != null) {
            sleepButton.setMessage(sleepLabel());
        }
    }

    @Override
    protected void renderBg(GuiGraphics g, float partialTick, int mouseX, int mouseY) {
        Panels.panel(g, leftPos, topPos, imageWidth, imageHeight);
        for (int i = 0; i < MachineRackBlockEntity.SLOTS; i++) {
            Slot slot = menu.slots.get(i);
            Panels.slot(g, leftPos + slot.x - 1, topPos + slot.y - 1);
        }
        // Progress arrow between inputs and outputs.
        int ax = leftPos + 66;
        int ay = topPos + 40;
        g.fill(ax, ay, ax + 24, ay + 6, 0xFF8B8B8B);
        g.fill(ax, ay, ax + Math.round(24 * menu.progress()), ay + 6, statusColor(menu.status()));
        // Chemical tank (Mekanism machines): a gauge under the arrow, tinted like the chemical.
        menu.tankChemical().ifPresent(k -> {
            int tx = leftPos + 66;
            int ty = topPos + 50;
            int tint = dev.rackmount.storage.ChemicalBridge.get().tint(k) | 0xFF000000;
            g.fill(tx, ty, tx + 24, ty + 4, 0xFF555555);
            g.fill(tx, ty, tx + Math.max(1, Math.round(24 * menu.tankFill())), ty + 4, tint);
        });
        // Fluid tanks: what recipes take above the arrow, what they give below it.
        fluidGauge(g, false, leftPos + 66, topPos + 33);
        fluidGauge(g, true, leftPos + 66, topPos + 57);
        // Chosen output (stonecutter).
        Panels.slot(g, leftPos + 145, topPos + 25);
        Item selected = menu.selected();
        if (selected != null) {
            g.renderItem(new ItemStack(selected), leftPos + 146, topPos + 26);
        }
        Panels.playerInventory(g, leftPos + 8, topPos + 84);
    }

    @Override
    protected void renderLabels(GuiGraphics g, int mouseX, int mouseY) {
        super.renderLabels(g, mouseX, mouseY);
        MachineStatus status = menu.status();
        Component text = Component.translatable("gui.rackmount.machine.status." + status.key());
        g.drawString(font, text, imageWidth - 8 - font.width(text), 6, statusColor(status), false);
        if (menu.groupId() >= 0) {
            g.drawString(font, Component.translatable("gui.rackmount.machine.group", menu.groupId()), 98, 64,
                    Panels.TEXT, false);
        }
        g.drawString(font, Component.translatable("gui.rackmount.machine.output"), 138, 15, Panels.TEXT, false);
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        super.render(g, mouseX, mouseY, partialTick);
        renderTooltip(g, mouseX, mouseY);
        if (menu.tankChemical().isPresent() && mouseX >= leftPos + 64 && mouseX < leftPos + 92
                && mouseY >= topPos + 48 && mouseY < topPos + 56) {
            g.renderTooltip(font, Component.translatable("gui.rackmount.machine.tank",
                    dev.rackmount.storage.ChemicalBridge.get().name(menu.tankChemical().get()),
                    String.format("%,d", menu.tankAmount())), mouseX, mouseY);
        }
        for (boolean out : new boolean[] {false, true}) {
            if (overFluid(out, mouseX, mouseY)) {
                var fluid = menu.fluid(out).get();
                g.renderTooltip(font, Component.translatable(out ? "gui.rackmount.machine.fluid_out" : "gui.rackmount.machine.fluid",
                        new net.neoforged.neoforge.fluids.FluidStack(fluid, 1).getHoverName(),
                        String.format("%,d", menu.fluidAmount(out))), mouseX, mouseY);
            }
        }
    }

    private void fluidGauge(GuiGraphics g, boolean out, int x, int y) {
        menu.fluid(out).ifPresent(fluid -> {
            g.fill(x, y, x + 24, y + 4, 0xFF555555);
            net.neoforged.neoforge.fluids.FluidStack stack = new net.neoforged.neoforge.fluids.FluidStack(fluid, 1_000);
            var ext = net.neoforged.neoforge.client.extensions.common.IClientFluidTypeExtensions.of(fluid);
            var sprite = minecraft.getTextureAtlas(net.minecraft.world.inventory.InventoryMenu.BLOCK_ATLAS)
                    .apply(ext.getStillTexture(stack));
            int tint = ext.getTintColor(stack);
            int w = Math.max(1, Math.round(24 * menu.fluidFill(out)));
            g.blit(x, y, 0, w, 4, sprite, ((tint >> 16) & 0xFF) / 255f, ((tint >> 8) & 0xFF) / 255f, (tint & 0xFF) / 255f, 1f);
        });
    }

    private boolean overFluid(boolean out, int mouseX, int mouseY) {
        int y = topPos + (out ? 57 : 33);
        return menu.fluid(out).isPresent() && mouseX >= leftPos + 64 && mouseX < leftPos + 92 && mouseY >= y - 2 && mouseY < y + 6;
    }

    private static int statusColor(MachineStatus status) {
        return switch (status) {
            case RUNNING, CRAFTING -> 0xFF2E9E4F;
            case IDLE, SLEEPING, WAKING -> 0xFF4A6FA5;
            case NO_POWER, OFFLINE, NO_CHEMICAL, NO_FLUID -> 0xFF8A6D1F;
            default -> 0xFFB03030;
        };
    }
}
