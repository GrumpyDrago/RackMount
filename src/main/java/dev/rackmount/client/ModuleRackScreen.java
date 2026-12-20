package dev.rackmount.client;

import dev.rackmount.content.menu.ModuleRackMenu;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.Slot;

/** The Pattern Rack (patterns, pattern priority) and Compute Rack (modules, jobs, memory) screens. */
public final class ModuleRackScreen extends AbstractContainerScreen<ModuleRackMenu> {

    public ModuleRackScreen(ModuleRackMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        imageWidth = 176;
        imageHeight = 166;
        inventoryLabelY = imageHeight - 94;
    }

    @Override
    protected void init() {
        super.init();
        if (menu.kind() == ModuleRackMenu.Kind.PATTERN) {
            int y = topPos + 26;
            addRenderableWidget(Button.builder(Component.literal("-"), b -> priority(-1)).bounds(leftPos + 8, y + 9, 16, 16).build());
            addRenderableWidget(Button.builder(Component.literal("+"), b -> priority(1)).bounds(leftPos + 30, y + 9, 16, 16).build());
        }
    }

    private void priority(int direction) {
        boolean big = hasShiftDown();
        int id = direction < 0 ? (big ? 2 : 0) : (big ? 3 : 1);
        minecraft.gameMode.handleInventoryButtonClick(menu.containerId, id);
    }

    @Override
    protected void renderBg(GuiGraphics g, float partialTick, int mouseX, int mouseY) {
        Panels.panel(g, leftPos, topPos, imageWidth, imageHeight);
        for (int i = 0; i < menu.rackSlotCount(); i++) {
            Slot slot = menu.slots.get(i);
            Panels.slot(g, leftPos + slot.x - 1, topPos + slot.y - 1);
        }
        Panels.playerInventory(g, leftPos + 8, topPos + 84);
    }

    @Override
    protected void renderLabels(GuiGraphics g, int mouseX, int mouseY) {
        super.renderLabels(g, mouseX, mouseY);
        if (menu.kind() == ModuleRackMenu.Kind.PATTERN) {
            g.drawString(font, Component.translatable("gui.rackmount.pattern_priority"), 8, 16, Panels.TEXT, false);
            String value = Integer.toString(menu.patternPriority());
            g.drawString(font, value, 27 - font.width(value) / 2, 54, Panels.TEXT, false);
        } else {
            g.drawString(font, Component.translatable("gui.rackmount.compute.memory"), 8, 17, Panels.TEXT, false);
            Component coprocessors = Component.translatable("gui.rackmount.compute.coprocessors");
            g.drawString(font, coprocessors, imageWidth - 8 - font.width(coprocessors), 17, Panels.TEXT, false);
            g.drawString(font, Component.translatable("gui.rackmount.compute.jobs", menu.runningJobs(), menu.parallel()),
                    8, 54, Panels.TEXT, false);
            Component memory = Component.translatable("gui.rackmount.compute.memory_per_job", Panels.compact(menu.memory()));
            g.drawString(font, memory, imageWidth - 8 - font.width(memory), 54, Panels.TEXT, false);
        }
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        super.render(g, mouseX, mouseY, partialTick);
        renderTooltip(g, mouseX, mouseY);
    }
}
