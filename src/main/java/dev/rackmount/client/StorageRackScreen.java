package dev.rackmount.client;

import dev.rackmount.content.blockentity.ServerSlotState;
import dev.rackmount.content.menu.StorageRackMenu;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;

/** The Storage Rack screen: 8 server slots, each with a state light, and the storage priority. */
public final class StorageRackScreen extends AbstractContainerScreen<StorageRackMenu> {

    public StorageRackScreen(StorageRackMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        imageWidth = 176;
        imageHeight = 166;
        inventoryLabelY = imageHeight - 94;
    }

    @Override
    protected void init() {
        super.init();
        int y = topPos + 26;
        addRenderableWidget(Button.builder(Component.literal("-"), b -> priority(-1))
                .bounds(leftPos + 8, y + 9, 16, 16).build());
        addRenderableWidget(Button.builder(Component.literal("+"), b -> priority(1))
                .bounds(leftPos + 30, y + 9, 16, 16).build());
    }

    private void priority(int direction) {
        boolean big = hasShiftDown();
        int id = direction < 0 ? (big ? 2 : 0) : (big ? 3 : 1);
        minecraft.gameMode.handleInventoryButtonClick(menu.containerId, id);
    }

    @Override
    protected void renderBg(GuiGraphics g, float partialTick, int mouseX, int mouseY) {
        Panels.panel(g, leftPos, topPos, imageWidth, imageHeight);
        for (int i = 0; i < StorageRackMenu.SLOTS; i++) {
            Slot slot = menu.slots.get(i);
            int x = leftPos + slot.x - 1;
            int y = topPos + slot.y - 1;
            Panels.slot(g, x, y);
            g.fill(x + 1, y + 18, x + 17, y + 20, color(menu.slotState(i)));
        }
        Panels.playerInventory(g, leftPos + 8, topPos + 84);
    }

    @Override
    protected void renderLabels(GuiGraphics g, int mouseX, int mouseY) {
        super.renderLabels(g, mouseX, mouseY);
        g.drawString(font, Component.translatable("gui.rackmount.storage_priority"), 8, 16, Panels.TEXT, false);
        String value = Integer.toString(menu.storagePriority());
        g.drawString(font, value, 27 - font.width(value) / 2, 54, Panels.TEXT, false);
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        super.render(g, mouseX, mouseY, partialTick);
        renderTooltip(g, mouseX, mouseY);
    }

    @Override
    protected List<Component> getTooltipFromContainerItem(ItemStack stack) {
        List<Component> lines = new ArrayList<>(super.getTooltipFromContainerItem(stack));
        if (hoveredSlot != null && hoveredSlot.index < StorageRackMenu.SLOTS) {
            ServerSlotState state = menu.slotState(hoveredSlot.index);
            lines.add(Component.translatable("gui.rackmount.slot." + state.name().toLowerCase(Locale.ROOT))
                    .withStyle(state == ServerSlotState.CONFLICT ? ChatFormatting.RED : ChatFormatting.GRAY));
        }
        return lines;
    }

    private static int color(ServerSlotState state) {
        return switch (state) {
            case EMPTY -> 0xFF5A5C62;
            case OFFLINE -> 0xFF5A5C62;
            case MOUNTED -> 0xFF46D26E;
            case WAITING -> 0xFFEB9B28;
            case CONFLICT -> 0xFFE13C3C;
        };
    }
}
