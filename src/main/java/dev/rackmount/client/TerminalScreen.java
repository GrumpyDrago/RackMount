package dev.rackmount.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.rackmount.content.block.RackStatus;
import dev.rackmount.content.menu.TerminalMenu;
import dev.rackmount.packet.TerminalExtractPayload;
import dev.rackmount.packet.TerminalFillPayload;
import dev.rackmount.storage.FluidKey;
import dev.rackmount.storage.ItemKey;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.client.extensions.common.IClientFluidTypeExtensions;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * The Terminal screen (DESIGN.md §14.4): a searchable, sortable grid of the network's items or
 * fluids above the player inventory.
 *
 * <p>Items tab: left-click takes a stack, right-click half a stack, shift-click a stack into the
 * inventory; clicking with an item on the cursor puts it in (right-click: one). Fluids tab:
 * left-click a fluid with an empty container to fill it; click anywhere else in the grid (or
 * right-click) with a full container to pour it in.
 */
public final class TerminalScreen extends AbstractContainerScreen<TerminalMenu> {

    private static final int COLS = 9;
    private static final int ROWS = 5;
    private static final int GRID_X = 8;
    private static final int GRID_Y = 34;
    private static final int SCROLL_X = 174;

    private enum Sort { COUNT, NAME }

    /** One grid cell: an item or a fluid, with its name for searching and sorting. */
    private record Entry(ItemKey item, FluidKey fluid, long amount, String name, String namespace) {
    }

    private EditBox search;
    private Button tabItems;
    private Button tabFluids;
    private Button sortButton;
    private boolean fluidTab;
    private Sort sort = Sort.COUNT;
    private List<Entry> entries = List.of();
    private int builtVersion = -1;
    private String builtQuery = "";
    private int scrollRow;
    private boolean draggingScroll;

    public TerminalScreen(TerminalMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        imageWidth = 195;
        imageHeight = 222;
        inventoryLabelY = imageHeight - 94;
    }

    @Override
    protected void init() {
        super.init();
        tabItems = addRenderableWidget(Button.builder(Component.translatable("gui.rackmount.terminal.items"), b -> setTab(false))
                .bounds(leftPos + 95, topPos + 3, 46, 13).build());
        tabFluids = addRenderableWidget(Button.builder(Component.translatable("gui.rackmount.terminal.fluids"), b -> setTab(true))
                .bounds(leftPos + 142, topPos + 3, 46, 13).build());
        search = new EditBox(font, leftPos + 9, topPos + 20, 118, 10, Component.translatable("gui.rackmount.terminal.search"));
        search.setBordered(true);
        search.setMaxLength(64);
        search.setHint(Component.translatable("gui.rackmount.terminal.search").withStyle(ChatFormatting.DARK_GRAY));
        search.setResponder(text -> rebuild());
        addRenderableWidget(search);
        sortButton = addRenderableWidget(Button.builder(sortLabel(), b -> {
            sort = sort == Sort.COUNT ? Sort.NAME : Sort.COUNT;
            b.setMessage(sortLabel());
            rebuild();
        }).bounds(leftPos + 131, topPos + 18, 57, 13).build());
        updateTabs();
        rebuild();
    }

    private Component sortLabel() {
        return Component.translatable("gui.rackmount.terminal.sort." + sort.name().toLowerCase(Locale.ROOT));
    }

    private void setTab(boolean fluids) {
        fluidTab = fluids;
        scrollRow = 0;
        updateTabs();
        rebuild();
    }

    private void updateTabs() {
        tabItems.active = fluidTab;
        tabFluids.active = !fluidTab;
    }

    // ---- contents ------------------------------------------------------------------------------

    private void rebuild() {
        builtVersion = menu.contentsVersion();
        builtQuery = search == null ? "" : search.getValue().trim().toLowerCase(Locale.ROOT);
        List<Entry> list = new ArrayList<>();
        if (fluidTab) {
            for (Map.Entry<FluidKey, Long> e : menu.fluids().entrySet()) {
                FluidKey key = e.getKey();
                list.add(new Entry(null, key, e.getValue(), key.name().getString(),
                        BuiltInRegistries.FLUID.getKey(key.fluid()).getNamespace()));
            }
        } else {
            for (Map.Entry<ItemKey, Long> e : menu.items().entrySet()) {
                ItemKey key = e.getKey();
                list.add(new Entry(key, null, e.getValue(), key.toStack(1).getHoverName().getString(),
                        BuiltInRegistries.ITEM.getKey(key.item()).getNamespace()));
            }
        }
        if (!builtQuery.isEmpty()) {
            boolean byMod = builtQuery.startsWith("@");
            String q = byMod ? builtQuery.substring(1) : builtQuery;
            list.removeIf(e -> !(byMod ? e.namespace().contains(q) : e.name().toLowerCase(Locale.ROOT).contains(q)));
        }
        Comparator<Entry> byName = Comparator.comparing(Entry::name, String.CASE_INSENSITIVE_ORDER);
        list.sort(sort == Sort.COUNT ? Comparator.comparingLong(Entry::amount).reversed().thenComparing(byName) : byName);
        entries = list;
        scrollRow = Math.min(scrollRow, maxScroll());
    }

    private int maxScroll() {
        int rows = (entries.size() + COLS - 1) / COLS;
        return Math.max(0, rows - ROWS);
    }

    private Entry entryAt(double mouseX, double mouseY) {
        int col = (int) Math.floor((mouseX - leftPos - GRID_X) / 18);
        int row = (int) Math.floor((mouseY - topPos - GRID_Y) / 18);
        if (col < 0 || col >= COLS || row < 0 || row >= ROWS) {
            return null;
        }
        int index = (scrollRow + row) * COLS + col;
        return index < entries.size() ? entries.get(index) : null;
    }

    private boolean inGrid(double mouseX, double mouseY) {
        double x = mouseX - leftPos - GRID_X;
        double y = mouseY - topPos - GRID_Y;
        return x >= 0 && x < COLS * 18 && y >= 0 && y < ROWS * 18;
    }

    private boolean inScrollbar(double mouseX, double mouseY) {
        double x = mouseX - leftPos - SCROLL_X;
        double y = mouseY - topPos - GRID_Y;
        return x >= 0 && x < 12 && y >= 0 && y < ROWS * 18;
    }

    // ---- drawing -------------------------------------------------------------------------------

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        if (builtVersion != menu.contentsVersion()) {
            rebuild();
        }
        super.render(g, mouseX, mouseY, partialTick);
        renderGridTooltip(g, mouseX, mouseY);
        renderTooltip(g, mouseX, mouseY);
    }

    @Override
    protected void renderBg(GuiGraphics g, float partialTick, int mouseX, int mouseY) {
        Panels.panel(g, leftPos, topPos, imageWidth, imageHeight);
        for (int row = 0; row < ROWS; row++) {
            for (int col = 0; col < COLS; col++) {
                Panels.slot(g, leftPos + GRID_X - 1 + col * 18, topPos + GRID_Y - 1 + row * 18);
            }
        }
        // Scrollbar track and thumb.
        int trackX = leftPos + SCROLL_X;
        int trackY = topPos + GRID_Y - 1;
        int trackH = ROWS * 18;
        g.fill(trackX, trackY, trackX + 12, trackY + trackH, 0xFF8B8B8B);
        int thumbH = 15;
        int max = maxScroll();
        int thumbY = trackY + (max == 0 ? 0 : (trackH - thumbH) * scrollRow / max);
        g.fill(trackX + 1, thumbY + 1, trackX + 11, thumbY + thumbH - 1, max == 0 ? 0xFFA0A0A0 : 0xFFE0E0E0);
        Panels.playerInventory(g, leftPos + 8, topPos + 140);

        for (int i = 0; i < ROWS * COLS; i++) {
            int index = scrollRow * COLS + i;
            if (index >= entries.size()) {
                break;
            }
            int x = leftPos + GRID_X + (i % COLS) * 18;
            int y = topPos + GRID_Y + (i / COLS) * 18;
            Entry e = entries.get(index);
            if (e.item() != null) {
                ItemStack stack = e.item().toStack(1);
                g.renderItem(stack, x, y);
                g.renderItemDecorations(font, stack, x, y, Panels.compact(e.amount()));
            } else {
                renderFluid(g, e.fluid(), x, y);
                drawCount(g, Panels.compact(e.amount() / 1_000) + "B", x, y);
            }
        }
        RackStatus status = menu.status();
        if (status != RackStatus.ONLINE) {
            g.fill(leftPos + GRID_X - 1, topPos + GRID_Y - 1, leftPos + GRID_X - 1 + COLS * 18,
                    topPos + GRID_Y - 1 + ROWS * 18, 0xC0101010);
            Component text = Component.translatable("status.rackmount." + status.getSerializedName());
            g.drawCenteredString(font, text, leftPos + GRID_X + COLS * 9, topPos + GRID_Y + ROWS * 9 - 4, 0xFFFF6060);
        }
    }

    private void renderFluid(GuiGraphics g, FluidKey key, int x, int y) {
        FluidStack stack = key.toStack(1_000);
        IClientFluidTypeExtensions ext = IClientFluidTypeExtensions.of(key.fluid());
        TextureAtlasSprite sprite = minecraft.getTextureAtlas(InventoryMenu.BLOCK_ATLAS).apply(ext.getStillTexture(stack));
        int tint = ext.getTintColor(stack);
        float a = ((tint >> 24) & 0xFF) / 255f;
        g.blit(x, y, 0, 16, 16, sprite, ((tint >> 16) & 0xFF) / 255f, ((tint >> 8) & 0xFF) / 255f, (tint & 0xFF) / 255f,
                a == 0 ? 1f : a);
    }

    private void drawCount(GuiGraphics g, String text, int x, int y) {
        g.pose().pushPose();
        g.pose().translate(0, 0, 200);
        g.drawString(font, text, x + 17 - font.width(text), y + 9, 0xFFFFFFFF, true);
        g.pose().popPose();
    }

    @Override
    protected void renderLabels(GuiGraphics g, int mouseX, int mouseY) {
        g.drawString(font, title, titleLabelX, titleLabelY, Panels.TEXT, false);
        g.drawString(font, playerInventoryTitle, inventoryLabelX, inventoryLabelY, Panels.TEXT, false);
        String count = Panels.compact(entries.size()) + " " + Component.translatable(fluidTab
                ? "gui.rackmount.terminal.fluid_types" : "gui.rackmount.terminal.item_types").getString();
        g.drawString(font, count, imageWidth - 8 - font.width(count), inventoryLabelY, Panels.TEXT, false);
    }

    private void renderGridTooltip(GuiGraphics g, int mouseX, int mouseY) {
        if (!menu.getCarried().isEmpty()) {
            return;
        }
        Entry e = entryAt(mouseX, mouseY);
        if (e == null) {
            return;
        }
        List<Component> lines = new ArrayList<>();
        if (e.item() != null) {
            lines.addAll(Screen.getTooltipFromItem(minecraft, e.item().toStack(1)));
            lines.add(Component.translatable("gui.rackmount.terminal.stored", String.format("%,d", e.amount()))
                    .withStyle(ChatFormatting.GRAY));
        } else {
            lines.add(e.fluid().name());
            lines.add(Component.translatable("gui.rackmount.terminal.stored_mb", String.format("%,d", e.amount()))
                    .withStyle(ChatFormatting.GRAY));
        }
        g.renderComponentTooltip(font, lines, mouseX, mouseY);
    }

    // ---- input ---------------------------------------------------------------------------------

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (inScrollbar(mouseX, mouseY)) {
            draggingScroll = true;
            scrollTo(mouseY);
            return true;
        }
        if (inGrid(mouseX, mouseY) && (button == 0 || button == 1)) {
            clickGrid(entryAt(mouseX, mouseY), button);
            return true;
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    private void clickGrid(Entry entry, int button) {
        if (menu.status() != RackStatus.ONLINE) {
            return;
        }
        boolean carrying = !menu.getCarried().isEmpty();
        if (fluidTab) {
            if (!carrying) {
                return;
            }
            if (entry != null && button == 0) {
                PacketDistributor.sendToServer(new TerminalFillPayload(menu.containerId, entry.fluid()));
            } else {
                minecraft.gameMode.handleInventoryButtonClick(menu.containerId, TerminalMenu.BUTTON_POUR);
            }
            return;
        }
        if (carrying) {
            minecraft.gameMode.handleInventoryButtonClick(menu.containerId,
                    button == 1 ? TerminalMenu.BUTTON_INSERT_ONE : TerminalMenu.BUTTON_INSERT_ALL);
            return;
        }
        if (entry == null) {
            return;
        }
        int stack = entry.item().toStack(1).getMaxStackSize();
        boolean shift = hasShiftDown();
        int amount = button == 1 && !shift ? (int) Math.max(1, (Math.min(stack, entry.amount()) + 1) / 2) : stack;
        PacketDistributor.sendToServer(new TerminalExtractPayload(menu.containerId, entry.item(), amount, shift));
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (draggingScroll) {
            scrollTo(mouseY);
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        draggingScroll = false;
        return super.mouseReleased(mouseX, mouseY, button);
    }

    private void scrollTo(double mouseY) {
        int max = maxScroll();
        double f = (mouseY - topPos - GRID_Y - 7) / (ROWS * 18 - 15);
        scrollRow = Math.clamp(Math.round(f * max), 0, max);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (inGrid(mouseX, mouseY) || inScrollbar(mouseX, mouseY)) {
            scrollRow = Math.clamp(scrollRow - (int) Math.signum(scrollY), 0, maxScroll());
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (search.isFocused()) {
            if (keyCode == InputConstants.KEY_ESCAPE) {
                search.setFocused(false);
                setFocused(null);
                return true;
            }
            search.keyPressed(keyCode, scanCode, modifiers);
            return true; // typing must not close the screen or drop items
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }
}
