package dev.rackmount.client;

import dev.rackmount.content.blockentity.InterfaceAdapter.Stock;
import dev.rackmount.content.menu.InterfaceAdapterMenu;
import dev.rackmount.packet.InterfaceStockPayload;
import dev.rackmount.storage.ChemicalBridge;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.level.material.Fluid;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * The Interface Adapter screen: import buffer and buffered fluid on top, 9 export slots below. Click
 * an export slot with an item to set its filter (right-click a slot with a filter to select it);
 * the row under the slots edits the selected slot: Keep/Push all, Item/Fluid, amount.
 */
public final class InterfaceAdapterScreen extends AbstractContainerScreen<InterfaceAdapterMenu> {

    private int selected = -1;
    private Button modeButton;
    private Button kindButton;
    private EditBox amountBox;
    /** Last values shown, to notice changes from the server. */
    private int shownAmount = -1;

    public InterfaceAdapterScreen(InterfaceAdapterMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        imageWidth = 176;
        imageHeight = 206;
        inventoryLabelY = imageHeight - 94;
    }

    @Override
    protected void init() {
        super.init();
        int y = topPos + InterfaceAdapterMenu.STOCK_Y + 21;
        modeButton = addRenderableWidget(Button.builder(Component.empty(), b -> send(menu.amount(selected),
                        !menu.pushAll(selected), menu.fluid(selected)))
                .bounds(leftPos + 7, y, 56, 14)
                .tooltip(Tooltip.create(Component.translatable("gui.rackmount.interface.mode.tooltip")))
                .build());
        kindButton = addRenderableWidget(Button.builder(Component.empty(), b -> send(menu.amount(selected),
                        menu.pushAll(selected), !menu.fluid(selected)))
                .bounds(leftPos + 65, y, 40, 14).build());
        amountBox = addRenderableWidget(new EditBox(font, leftPos + 108, y + 1, 60, 12,
                Component.translatable("gui.rackmount.interface.amount")));
        amountBox.setFilter(s -> s.isEmpty() || s.matches("\\d{1,9}"));
        amountBox.setResponder(s -> {
            if (selected >= 0 && !s.isEmpty() && Integer.parseInt(s) != menu.amount(selected)) {
                send(Integer.parseInt(s), menu.pushAll(selected), menu.fluid(selected));
            }
        });
        refreshControls();
    }

    private void send(int amount, boolean pushAll, boolean fluid) {
        if (selected >= 0) {
            PacketDistributor.sendToServer(new InterfaceStockPayload(menu.containerId, selected, amount, pushAll, fluid));
        }
    }

    @Override
    protected void slotClicked(Slot slot, int slotId, int button, net.minecraft.world.inventory.ClickType type) {
        if (slot != null && slotId >= InterfaceAdapterMenu.FIRST_STOCK && slotId < InterfaceAdapterMenu.FIRST_STOCK + InterfaceAdapterMenu.STOCK) {
            int stock = slotId - InterfaceAdapterMenu.FIRST_STOCK;
            if (button == 1 && menu.getCarried().isEmpty()) {
                selected = menu.filter(stock).isEmpty() ? -1 : stock; // right-click: select only
                shownAmount = -1;
                refreshControls();
                return;
            }
            selected = menu.getCarried().isEmpty() ? -1 : stock;
            shownAmount = -1;
        }
        super.slotClicked(slot, slotId, button, type);
    }

    @Override
    protected void containerTick() {
        super.containerTick();
        if (selected >= 0 && menu.filter(selected).isEmpty()) {
            selected = -1;
        }
        refreshControls();
    }

    private void refreshControls() {
        boolean on = selected >= 0;
        modeButton.visible = on;
        kindButton.visible = on && Stock.holdsContents(menu.filter(Math.max(0, selected)));
        amountBox.visible = on && !menu.pushAll(Math.max(0, selected));
        if (!on) {
            return;
        }
        modeButton.setMessage(Component.translatable(menu.pushAll(selected)
                ? "gui.rackmount.interface.push_all" : "gui.rackmount.interface.keep"));
        kindButton.setMessage(Component.translatable(!menu.fluid(selected) ? "gui.rackmount.interface.item"
                : Stock.fluidIn(menu.filter(selected)).isPresent() ? "gui.rackmount.interface.fluid"
                : "gui.rackmount.interface.chemical"));
        int amount = menu.amount(selected);
        if (amount != shownAmount && !amountBox.isFocused()) {
            shownAmount = amount;
            amountBox.setValue(Integer.toString(amount));
        }
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (amountBox.isFocused() && amountBox.visible && keyCode != 256) {
            return amountBox.keyPressed(keyCode, scanCode, modifiers) || true; // keep "e" from closing
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    protected void renderBg(GuiGraphics g, float partialTick, int mouseX, int mouseY) {
        Panels.panel(g, leftPos, topPos, imageWidth, imageHeight);
        for (int i = 0; i < InterfaceAdapterMenu.BUFFER + InterfaceAdapterMenu.STOCK; i++) {
            Slot slot = menu.slots.get(i);
            Panels.slot(g, leftPos + slot.x - 1, topPos + slot.y - 1);
        }
        if (selected >= 0) {
            Slot s = menu.slots.get(InterfaceAdapterMenu.FIRST_STOCK + selected);
            int x = leftPos + s.x - 1;
            int y = topPos + s.y - 1;
            g.renderOutline(x - 1, y - 1, 20, 20, 0xFFFFD040);
        }
        Panels.playerInventory(g, leftPos + 8, topPos + 124);
    }

    @Override
    protected void renderLabels(GuiGraphics g, int mouseX, int mouseY) {
        super.renderLabels(g, mouseX, mouseY);
        g.drawString(font, Component.translatable("gui.rackmount.interface.import"), 8, 18, Panels.TEXT, false);
        Fluid fluid = menu.bufferedFluid();
        Component buffered = fluid != null
                ? Component.translatable("gui.rackmount.interface.fluid_buffer",
                        Panels.compact(menu.bufferedFluidAmount()), new FluidStack(fluid, 1).getHoverName())
                : menu.bufferedChemical().map(k -> (Component) Component.translatable("gui.rackmount.interface.fluid_buffer",
                        Panels.compact(menu.bufferedChemicalAmount()), ChemicalBridge.get().name(k))).orElse(null);
        if (buffered != null) {
            g.drawString(font, buffered, imageWidth - 8 - font.width(buffered), 18, Panels.TEXT, false);
        }
        g.drawString(font, Component.translatable("gui.rackmount.interface.export"), 8, InterfaceAdapterMenu.STOCK_Y - 10,
                Panels.TEXT, false);
        // Amount (or "all") under each filter.
        g.pose().pushPose();
        g.pose().translate(0, 0, 300);
        for (int i = 0; i < InterfaceAdapterMenu.STOCK; i++) {
            if (menu.filter(i).isEmpty()) {
                continue;
            }
            String text = menu.pushAll(i) ? "*" : Panels.compact(menu.amount(i)) + (menu.fluid(i) ? "mB" : "");
            float scale = 0.5f;
            int x = 8 + i * 18 + 17;
            g.pose().pushPose();
            g.pose().scale(scale, scale, 1);
            g.drawString(font, text, (int) ((x - font.width(text) * scale) / scale),
                    (int) ((InterfaceAdapterMenu.STOCK_Y + 12) / scale), menu.fluid(i) ? 0xFF55AAFF : 0xFFFFFFFF, true);
            g.pose().popPose();
        }
        g.pose().popPose();
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        super.render(g, mouseX, mouseY, partialTick);
        renderTooltip(g, mouseX, mouseY);
    }
}
