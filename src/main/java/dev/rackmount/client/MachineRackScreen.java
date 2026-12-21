package dev.rackmount.client;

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
 * The Machine Rack screen: server slot, the inputs, a progress arrow, the outputs and the upgrade
 * slots of the rack's layout (DESIGN.md §7.6), status, the sleep mode button and, for servers that
 * need one, the chosen output with previous/next buttons (such servers have no upgrade slots, so
 * both share the right-hand column).
 */
public final class MachineRackScreen extends AbstractContainerScreen<MachineRackMenu> {

    /** The progress arrow and the tank gauges, between the inputs and the outputs. */
    private static final int ARROW_X = 100;

    private Button sleepButton;
    private Button sortButton;
    private final MachineRackMenu.Geometry geometry;
    private final boolean factory;
    /** Where the tank gauges sit: by the arrow, or (factories) under the server column. */
    private final int gaugeX;
    private final int gaugeY;

    public MachineRackScreen(MachineRackMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        geometry = MachineRackMenu.geometry(menu.layout());
        factory = menu.layout().isFactory();
        imageWidth = geometry.width();
        imageHeight = geometry.height();
        inventoryLabelY = geometry.inventoryY() - 11;
        inventoryLabelX = geometry.inventoryX();
        gaugeX = factory ? 8 : ARROW_X;
        gaugeY = factory ? 41 + menu.layout().sharedInputs() * 18 : 33;
    }

    @Override
    protected void init() {
        super.init();
        int buttonY = factory ? geometry.inventoryY() - 46 : 60;
        sleepButton = addRenderableWidget(Button.builder(sleepLabel(), b -> click(MachineRackMenu.BUTTON_SLEEP))
                .bounds(leftPos + 6, topPos + buttonY, 32, 14)
                .tooltip(net.minecraft.client.gui.components.Tooltip.create(
                        Component.translatable("gui.rackmount.machine.sleep.tooltip")))
                .build());
        if (factory) {
            sortButton = addRenderableWidget(Button.builder(sortLabel(), b -> click(MachineRackMenu.BUTTON_SORT))
                    .bounds(leftPos + 6, topPos + buttonY + 16, 32, 14)
                    .tooltip(net.minecraft.client.gui.components.Tooltip.create(
                            Component.translatable("gui.rackmount.machine.sort.tooltip")))
                    .build());
        }
        if (choosesOutput()) {
            addRenderableWidget(Button.builder(Component.literal("<"), b -> click(MachineRackMenu.BUTTON_PREVIOUS))
                    .bounds(leftPos + 165, topPos + 46, 12, 14).build());
            addRenderableWidget(Button.builder(Component.literal(">"), b -> click(MachineRackMenu.BUTTON_NEXT))
                    .bounds(leftPos + 179, topPos + 46, 12, 14).build());
        }
    }

    /** The chosen-output column: for layouts without upgrades and with one input and output (stonecutter). */
    private boolean choosesOutput() {
        return !factory && menu.layout().upgrades().isEmpty() && menu.layout().inputs() == 1 && menu.layout().outputs() == 1;
    }

    /** The chemical gauge: under the arrow, or first in a factory's left column. */
    private int chemicalOffset() {
        return factory ? 0 : 17;
    }

    /** The fluid gauges: above and below the arrow, or under the chemical gauge in a factory. */
    private int fluidOffset(boolean out) {
        return factory ? (out ? 12 : 6) : (out ? 24 : 0);
    }

    private Component sortLabel() {
        return Component.translatable(menu.autoSort() ? "gui.rackmount.machine.sort_on" : "gui.rackmount.machine.sort_off");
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
        if (sortButton != null) {
            sortButton.setMessage(sortLabel());
        }
    }

    @Override
    protected void renderBg(GuiGraphics g, float partialTick, int mouseX, int mouseY) {
        Panels.panel(g, leftPos, topPos, imageWidth, imageHeight);
        for (int i = 0; i < menu.rackSlots(); i++) {
            Slot slot = menu.slots.get(i);
            Panels.slot(g, leftPos + slot.x - 1, topPos + slot.y - 1);
        }
        if (factory) {
            // A progress bar under each lane's inputs.
            int by = topPos + MachineRackMenu.laneOutputY(menu.layout()) - 7;
            for (int lane = 0; lane < menu.layout().lanes(); lane++) {
                int bx = leftPos + MachineRackMenu.LANES_X + lane * 18;
                g.fill(bx, by, bx + 16, by + 4, 0xFF8B8B8B);
                g.fill(bx, by, bx + Math.round(16 * menu.laneProgress(lane)), by + 4, statusColor(menu.status()));
            }
        } else {
            // Progress arrow between inputs and outputs.
            int ax = leftPos + ARROW_X;
            int ay = topPos + 40;
            g.fill(ax, ay, ax + 24, ay + 6, 0xFF8B8B8B);
            g.fill(ax, ay, ax + Math.round(24 * menu.progress()), ay + 6, statusColor(menu.status()));
        }
        // Chemical tank (Mekanism machines): a gauge tinted like the chemical.
        menu.tankChemical().ifPresent(k -> {
            int tx = leftPos + gaugeX;
            int ty = topPos + gaugeY + chemicalOffset();
            int tint = dev.rackmount.storage.ChemicalBridge.get().tint(k) | 0xFF000000;
            g.fill(tx, ty, tx + 24, ty + 4, 0xFF555555);
            g.fill(tx, ty, tx + Math.max(1, Math.round(24 * menu.tankFill())), ty + 4, tint);
        });
        // Fluid tanks: what recipes take above the arrow, what they give below it.
        fluidGauge(g, false, leftPos + gaugeX, topPos + gaugeY + fluidOffset(false));
        fluidGauge(g, true, leftPos + gaugeX, topPos + gaugeY + fluidOffset(true));
        // Chosen output (stonecutter).
        if (choosesOutput()) {
            Panels.slot(g, leftPos + MachineRackMenu.UPGRADE_X - 1, topPos + 25);
            Item selected = menu.selected();
            if (selected != null) {
                g.renderItem(new ItemStack(selected), leftPos + MachineRackMenu.UPGRADE_X, topPos + 26);
            }
        }
        Panels.playerInventory(g, leftPos + geometry.inventoryX(), topPos + geometry.inventoryY());
    }

    @Override
    protected void renderLabels(GuiGraphics g, int mouseX, int mouseY) {
        super.renderLabels(g, mouseX, mouseY);
        MachineStatus status = menu.status();
        Component text = Component.translatable("gui.rackmount.machine.status." + status.key());
        g.drawString(font, text, imageWidth - 8 - font.width(text), 6, statusColor(status), false);
        if (menu.groupId() >= 0 && !factory) {
            g.drawString(font, Component.translatable("gui.rackmount.machine.group", menu.groupId()), 128, 66,
                    Panels.TEXT, false);
        }
        if (choosesOutput()) {
            g.drawString(font, Component.translatable("gui.rackmount.machine.output"), 160, 15, Panels.TEXT, false);
        }
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        super.render(g, mouseX, mouseY, partialTick);
        renderTooltip(g, mouseX, mouseY);
        // An empty upgrade slot says what it takes.
        int firstUpgrade = 1 + menu.layout().inputSlots() + menu.layout().outputSlots();
        for (int i = 0; i < menu.layout().upgrades().size(); i++) {
            Slot slot = menu.slots.get(firstUpgrade + i);
            if (!slot.hasItem() && menu.getCarried().isEmpty() && isHovering(slot.x, slot.y, 16, 16, mouseX, mouseY)) {
                var kind = menu.layout().upgrades().get(i).kind();
                g.renderTooltip(font, Component.translatable("gui.rackmount.machine.upgrade",
                        Component.translatable("upgrade." + kind.getNamespace() + "." + kind.getPath()),
                        menu.layout().upgrades().get(i).max()), mouseX, mouseY);
            }
        }
        if (menu.tankChemical().isPresent() && mouseX >= leftPos + gaugeX - 2 && mouseX < leftPos + gaugeX + 26
                && mouseY >= topPos + gaugeY + chemicalOffset() - 2 && mouseY < topPos + gaugeY + chemicalOffset() + 6) {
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
        int y = topPos + gaugeY + fluidOffset(out);
        return menu.fluid(out).isPresent() && mouseX >= leftPos + gaugeX - 2 && mouseX < leftPos + gaugeX + 26
                && mouseY >= y - 2 && mouseY < y + 6;
    }

    private static int statusColor(MachineStatus status) {
        return switch (status) {
            case RUNNING, CRAFTING -> 0xFF2E9E4F;
            case IDLE, SLEEPING, WAKING -> 0xFF4A6FA5;
            case NO_POWER, OFFLINE, NO_CHEMICAL, NO_FLUID, NO_TOOLS -> 0xFF8A6D1F;
            default -> 0xFFB03030;
        };
    }
}
