package dev.rackmount.client;

import dev.rackmount.content.item.AccessCardItem;
import dev.rackmount.content.menu.SecurityRackMenu;
import dev.rackmount.core.security.Permission;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

/**
 * The Security Rack screen: 18 Access Card slots; right-click a card to select it, then toggle its
 * permissions with the buttons below (green = allowed).
 */
public final class SecurityRackScreen extends AbstractContainerScreen<SecurityRackMenu> {

    private final List<Button> toggles = new ArrayList<>();
    private int selected = -1;

    public SecurityRackScreen(SecurityRackMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        imageWidth = 176;
        imageHeight = 166;
        inventoryLabelY = imageHeight - 94;
    }

    @Override
    protected void init() {
        super.init();
        toggles.clear();
        Permission[] all = Permission.values();
        for (int i = 0; i < all.length; i++) {
            Permission p = all[i];
            Button b = addRenderableWidget(Button.builder(Component.empty(), btn -> toggle(p))
                    .bounds(leftPos + 8 + i * 27, topPos + 57, 26, 12).build());
            toggles.add(b);
        }
        refresh();
    }

    private void toggle(Permission p) {
        if (selected >= 0) {
            minecraft.gameMode.handleInventoryButtonClick(menu.containerId,
                    selected * SecurityRackMenu.BUTTONS_PER_SLOT + p.ordinal());
        }
    }

    @Override
    protected void slotClicked(Slot slot, int slotId, int button, ClickType type) {
        if (slot != null && slotId >= 0 && slotId < SecurityRackMenu.SLOTS && button == 1 && menu.getCarried().isEmpty()
                && type == ClickType.PICKUP && slot.hasItem()) {
            selected = slotId; // right-click a card: select it
            refresh();
            return;
        }
        super.slotClicked(slot, slotId, button, type);
    }

    @Override
    protected void containerTick() {
        super.containerTick();
        refresh();
    }

    private void refresh() {
        ItemStack card = selected >= 0 ? menu.slots.get(selected).getItem() : ItemStack.EMPTY;
        if (AccessCardItem.holder(card).isEmpty()) {
            selected = -1;
        }
        int mask = selected >= 0 ? AccessCardItem.permissions(card) : 0;
        Permission[] all = Permission.values();
        for (int i = 0; i < all.length; i++) {
            Button b = toggles.get(i);
            b.visible = selected >= 0;
            boolean on = (mask & all[i].bit()) != 0;
            String key = "permission.rackmount." + all[i].name().toLowerCase(Locale.ROOT);
            b.setMessage(Component.translatable(key + ".short").withColor(on ? 0x55FF55 : 0xAAAAAA));
            b.setTooltip(net.minecraft.client.gui.components.Tooltip.create(Component.translatable(key)));
        }
    }

    @Override
    protected void renderBg(GuiGraphics g, float partialTick, int mouseX, int mouseY) {
        Panels.panel(g, leftPos, topPos, imageWidth, imageHeight);
        for (int i = 0; i < SecurityRackMenu.SLOTS; i++) {
            Slot slot = menu.slots.get(i);
            Panels.slot(g, leftPos + slot.x - 1, topPos + slot.y - 1);
        }
        if (selected >= 0) {
            Slot s = menu.slots.get(selected);
            g.renderOutline(leftPos + s.x - 2, topPos + s.y - 2, 20, 20, 0xFFFFD040);
        }
        Panels.playerInventory(g, leftPos + 8, topPos + 84);
    }

    @Override
    protected void renderLabels(GuiGraphics g, int mouseX, int mouseY) {
        super.renderLabels(g, mouseX, mouseY);
        Component owner = Component.translatable("gui.rackmount.security.owner", menu.ownerName());
        g.drawString(font, owner, imageWidth - 8 - font.width(owner), 6, Panels.TEXT, false);
        if (selected < 0) {
            g.drawString(font, Component.translatable("gui.rackmount.security.select"), 8, 60, Panels.TEXT, false);
        }
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        super.render(g, mouseX, mouseY, partialTick);
        renderTooltip(g, mouseX, mouseY);
    }
}
