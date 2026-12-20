package dev.rackmount.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.rackmount.content.block.RackStatus;
import dev.rackmount.content.menu.TerminalMenu;
import dev.rackmount.core.crafting.CraftPlan;
import dev.rackmount.data.ServerType;
import dev.rackmount.data.ServerTypes;
import dev.rackmount.packet.CraftingPayloads;
import dev.rackmount.packet.TerminalExtractPayload;
import dev.rackmount.packet.TerminalFillChemicalPayload;
import dev.rackmount.packet.TerminalFillPayload;
import dev.rackmount.storage.ChemicalBridge;
import dev.rackmount.storage.ChemicalKey;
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
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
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
 *
 * <p>Crafting (DESIGN.md §9.3): items the network can craft are listed too ("Craft" when none is
 * stored). Middle-click one, or click one that is not stored, to choose an amount and see the
 * plan; Start runs it. The Jobs tab lists the network's jobs; click × to cancel one. A Pattern
 * Terminal has the pattern encoder on its right.
 */
public final class TerminalScreen extends AbstractContainerScreen<TerminalMenu> {

    private static final int COLS = 9;
    private static final int ROWS = 5;
    private static final int GRID_X = 8;
    private static final int GRID_Y = 34;
    private static final int SCROLL_X = 174;

    private static final int PATTERN_WIDTH = 300;
    private static final int OVERLAY_X = 7;
    private static final int OVERLAY_Y = 17;
    private static final int OVERLAY_W = 181;
    private static final int OVERLAY_H = 110;

    private enum Sort { COUNT, NAME }

    private enum Tab { ITEMS, FLUIDS, CHEMICALS, JOBS }

    /** One grid cell: an item or a fluid, with its name for searching and sorting. */
    private record Entry(ItemKey item, FluidKey fluid, ChemicalKey chemical, long amount, String name, String namespace,
                         boolean craftable) {
    }

    private EditBox search;
    private Button tabItems;
    private Button tabFluids;
    private Button tabJobs;
    /** Only with Mekanism; then the four tabs show icons. */
    private Button tabChemicals;
    private final Map<Button, ItemStack> tabIcons = new java.util.LinkedHashMap<>();
    private Button sortButton;
    private Tab tab = Tab.ITEMS;
    // The craft panel: open while craftKey is set.
    private ItemKey craftKey;
    private EditBox amountBox;
    private Button planButton;
    private Button startButton;
    private Button backButton;
    private int requested = -1;
    private int shownPreview = -1;
    // Pattern Terminal buttons.
    private Button modeButton;
    private Button typePrev;
    private Button typeNext;
    private Button choiceButton;
    private Sort sort = Sort.COUNT;
    private List<Entry> entries = List.of();
    private int builtVersion = -1;
    private String builtQuery = "";
    private int scrollRow;
    private boolean draggingScroll;

    public TerminalScreen(TerminalMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        imageWidth = menu.patterns() ? PATTERN_WIDTH : 195;
        imageHeight = 222;
        inventoryLabelY = imageHeight - 94;
    }

    @Override
    protected void init() {
        super.init();
        tabIcons.clear();
        if (ChemicalBridge.get().present()) {
            // Four tabs do not fit as words: icons with the name as tooltip.
            tabItems = iconTab(0, "gui.rackmount.terminal.items", new ItemStack(Items.CHEST), Tab.ITEMS);
            tabFluids = iconTab(1, "gui.rackmount.terminal.fluids", new ItemStack(Items.WATER_BUCKET), Tab.FLUIDS);
            ItemStack tank = new ItemStack(BuiltInRegistries.ITEM.get(
                    ResourceLocation.fromNamespaceAndPath("mekanism", "basic_chemical_tank")));
            tabChemicals = iconTab(2, "gui.rackmount.terminal.chemicals",
                    tank.isEmpty() ? new ItemStack(Items.GLASS_BOTTLE) : tank, Tab.CHEMICALS);
            tabJobs = iconTab(3, "gui.rackmount.terminal.jobs", new ItemStack(Items.CRAFTING_TABLE), Tab.JOBS);
        } else {
            tabItems = addRenderableWidget(Button.builder(Component.translatable("gui.rackmount.terminal.items"), b -> setTab(Tab.ITEMS))
                    .bounds(leftPos + 96, topPos + 3, 31, 13).build());
            tabFluids = addRenderableWidget(Button.builder(Component.translatable("gui.rackmount.terminal.fluids"), b -> setTab(Tab.FLUIDS))
                    .bounds(leftPos + 127, topPos + 3, 31, 13).build());
            tabJobs = addRenderableWidget(Button.builder(Component.translatable("gui.rackmount.terminal.jobs"), b -> setTab(Tab.JOBS))
                    .bounds(leftPos + 158, topPos + 3, 31, 13).build());
            tabChemicals = null;
            if (tab == Tab.CHEMICALS) {
                tab = Tab.ITEMS;
            }
        }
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
        amountBox = new EditBox(font, leftPos + OVERLAY_X + 8, topPos + OVERLAY_Y + 30, 70, 12,
                Component.translatable("gui.rackmount.craft.amount"));
        amountBox.setMaxLength(7);
        amountBox.setFilter(text -> text.chars().allMatch(Character::isDigit));
        addRenderableWidget(amountBox);
        planButton = addRenderableWidget(Button.builder(Component.translatable("gui.rackmount.craft.plan"), b -> sendRequest())
                .bounds(leftPos + OVERLAY_X + 84, topPos + OVERLAY_Y + 29, 44, 14).build());
        startButton = addRenderableWidget(Button.builder(Component.translatable("gui.rackmount.craft.start"), b -> sendStart())
                .bounds(leftPos + OVERLAY_X + 84, topPos + OVERLAY_Y + OVERLAY_H - 18, 44, 14).build());
        backButton = addRenderableWidget(Button.builder(Component.translatable("gui.rackmount.craft.back"), b -> closeCraft())
                .bounds(leftPos + OVERLAY_X + 132, topPos + OVERLAY_Y + OVERLAY_H - 18, 44, 14).build());
        if (menu.patterns()) {
            int x = leftPos + 198;
            modeButton = addRenderableWidget(Button.builder(Component.empty(), b -> button(TerminalMenu.BUTTON_MODE))
                    .bounds(x, topPos + 3, 82, 13).build());
            addRenderableWidget(Button.builder(Component.literal("×"), b -> button(TerminalMenu.BUTTON_CLEAR))
                    .bounds(x + 84, topPos + 3, 14, 13).tooltip(net.minecraft.client.gui.components.Tooltip.create(
                            Component.translatable("gui.rackmount.pattern.clear"))).build());
            typePrev = addRenderableWidget(Button.builder(Component.literal("<"), b -> button(TerminalMenu.BUTTON_TYPE_PREV))
                    .bounds(x, topPos + 19, 12, 13).build());
            typeNext = addRenderableWidget(Button.builder(Component.literal(">"), b -> button(TerminalMenu.BUTTON_TYPE_NEXT))
                    .bounds(x + 86, topPos + 19, 12, 13).build());
            addRenderableWidget(Button.builder(Component.translatable("gui.rackmount.pattern.encode"), b -> button(TerminalMenu.BUTTON_ENCODE))
                    .bounds(x + 25, topPos + TerminalMenu.BLANK_Y - 1, 46, 18).build());
            choiceButton = addRenderableWidget(Button.builder(Component.translatable("gui.rackmount.pattern.choice"), b -> button(TerminalMenu.BUTTON_CHOICE))
                    .bounds(x, topPos + 120, 98, 13).build());
        }
        updateTabs();
        updateCraftWidgets();
        rebuild();
    }

    private void button(int id) {
        minecraft.gameMode.handleInventoryButtonClick(menu.containerId, id);
    }

    @Override
    protected void containerTick() {
        super.containerTick();
        if (modeButton != null) {
            boolean processing = menu.processing();
            modeButton.setMessage(Component.translatable(processing ? "gui.rackmount.pattern.processing" : "gui.rackmount.pattern.crafting"));
            typePrev.visible = processing;
            typeNext.visible = processing;
            choiceButton.visible = processing;
        }
        if (craftKey != null && shownPreview != menu.previewVersion()) {
            shownPreview = menu.previewVersion();
            updateCraftWidgets();
        }
    }

    // ---- craft panel ---------------------------------------------------------------------------

    private void openCraft(ItemKey key) {
        craftKey = key;
        requested = -1;
        shownPreview = menu.previewVersion();
        amountBox.setValue("1");
        setFocused(amountBox);
        amountBox.setFocused(true);
        updateCraftWidgets();
    }

    private void closeCraft() {
        craftKey = null;
        requested = -1;
        amountBox.setFocused(false);
        updateCraftWidgets();
    }

    /** The preview of the latest request, if it has come. */
    private CraftingPayloads.Preview currentPreview() {
        CraftingPayloads.Preview p = menu.preview();
        return p != null && craftKey != null && requested >= 0 && p.id() >= requested && p.target().equals(craftKey) ? p : null;
    }

    private void updateCraftWidgets() {
        boolean open = craftKey != null;
        amountBox.visible = open;
        planButton.visible = open;
        backButton.visible = open;
        CraftingPayloads.Preview p = currentPreview();
        startButton.visible = open && p != null;
        startButton.active = p != null && p.status() == CraftPlan.Status.OK.ordinal() && p.compute();
        search.visible = !open;
        sortButton.visible = !open && tab != Tab.JOBS;
    }

    private void sendRequest() {
        if (craftKey == null || amountBox.getValue().isEmpty()) {
            return;
        }
        int amount = Math.max(1, Integer.parseInt(amountBox.getValue()));
        // Previews carry the server's request number: anything newer than the last one seen answers this.
        requested = menu.preview() == null ? 1 : menu.preview().id() + 1;
        PacketDistributor.sendToServer(new CraftingPayloads.Request(menu.containerId, craftKey, amount));
        updateCraftWidgets();
    }

    private void sendStart() {
        CraftingPayloads.Preview p = currentPreview();
        if (p != null) {
            PacketDistributor.sendToServer(new CraftingPayloads.Start(menu.containerId, p.id()));
            closeCraft();
            setTab(Tab.JOBS);
        }
    }

    private Component sortLabel() {
        return Component.translatable("gui.rackmount.terminal.sort." + sort.name().toLowerCase(Locale.ROOT));
    }

    private Button iconTab(int index, String name, ItemStack icon, Tab target) {
        Button b = addRenderableWidget(Button.builder(Component.empty(), x -> setTab(target))
                .bounds(leftPos + 96 + index * 23, topPos + 3, 23, 13)
                .tooltip(net.minecraft.client.gui.components.Tooltip.create(Component.translatable(name))).build());
        tabIcons.put(b, icon);
        return b;
    }

    private void renderTabIcons(GuiGraphics g) {
        tabIcons.forEach((b, icon) -> {
            g.pose().pushPose();
            g.pose().translate(b.getX() + (b.getWidth() - 12) / 2f, b.getY() + 0.5f, 0);
            g.pose().scale(0.75f, 0.75f, 1);
            g.renderItem(icon, 0, 0);
            g.pose().popPose();
        });
    }

    private void setTab(Tab next) {
        tab = next;
        scrollRow = 0;
        updateTabs();
        rebuild();
    }

    private void updateTabs() {
        tabItems.active = tab != Tab.ITEMS;
        tabFluids.active = tab != Tab.FLUIDS;
        if (tabChemicals != null) {
            tabChemicals.active = tab != Tab.CHEMICALS;
        }
        tabJobs.active = tab != Tab.JOBS;
        if (sortButton != null) {
            sortButton.visible = tab != Tab.JOBS && craftKey == null;
        }
    }

    // ---- contents ------------------------------------------------------------------------------

    private void rebuild() {
        builtVersion = menu.contentsVersion();
        builtQuery = search == null ? "" : search.getValue().trim().toLowerCase(Locale.ROOT);
        List<Entry> list = new ArrayList<>();
        if (tab == Tab.FLUIDS) {
            for (Map.Entry<FluidKey, Long> e : menu.fluids().entrySet()) {
                FluidKey key = e.getKey();
                list.add(new Entry(null, key, null, e.getValue(), key.name().getString(),
                        BuiltInRegistries.FLUID.getKey(key.fluid()).getNamespace(), false));
            }
        } else if (tab == Tab.CHEMICALS) {
            for (Map.Entry<ChemicalKey, Long> e : menu.chemicals().entrySet()) {
                ChemicalKey key = e.getKey();
                list.add(new Entry(null, null, key, e.getValue(), ChemicalBridge.get().name(key).getString(),
                        key.id().getNamespace(), false));
            }
        } else {
            Map<ItemKey, Long> stored = menu.items();
            for (Map.Entry<ItemKey, Long> e : stored.entrySet()) {
                ItemKey key = e.getKey();
                list.add(new Entry(key, null, null, e.getValue(), key.toStack(1).getHoverName().getString(),
                        BuiltInRegistries.ITEM.getKey(key.item()).getNamespace(), menu.craftables().contains(key)));
            }
            for (ItemKey key : menu.craftables()) {
                if (!stored.containsKey(key)) {
                    list.add(new Entry(key, null, null, 0, key.toStack(1).getHoverName().getString(),
                            BuiltInRegistries.ITEM.getKey(key.item()).getNamespace(), true));
                }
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
        if (tab == Tab.JOBS) {
            return Math.max(0, menu.jobs().size() - ROWS);
        }
        int rows = (entries.size() + COLS - 1) / COLS;
        return Math.max(0, rows - ROWS);
    }

    private Entry entryAt(double mouseX, double mouseY) {
        if (tab == Tab.JOBS || craftKey != null) {
            return null;
        }
        int col = (int) Math.floor((mouseX - leftPos - GRID_X) / 18);
        int row = (int) Math.floor((mouseY - topPos - GRID_Y) / 18);
        if (col < 0 || col >= COLS || row < 0 || row >= ROWS) {
            return null;
        }
        int index = (scrollRow + row) * COLS + col;
        return index < entries.size() ? entries.get(index) : null;
    }

    /** The network entry under the mouse, for recipe viewers: an ItemStack or a FluidStack, and its slot. */
    public record Hovered(Object ingredient, int x, int y) {
    }

    /** What a recipe viewer should show for the mouse position (R / U lookups from the grid). */
    public java.util.Optional<Hovered> hovered(double mouseX, double mouseY) {
        Entry e = entryAt(mouseX, mouseY);
        if (e == null) {
            return java.util.Optional.empty();
        }
        int col = (int) Math.floor((mouseX - leftPos - GRID_X) / 18);
        int row = (int) Math.floor((mouseY - topPos - GRID_Y) / 18);
        int x = leftPos + GRID_X + col * 18;
        int y = topPos + GRID_Y + row * 18;
        if (e.item() != null) {
            return java.util.Optional.of(new Hovered(e.item().toStack(1), x, y));
        }
        if (e.fluid() != null) {
            return java.util.Optional.of(new Hovered(e.fluid().toStack(1_000), x, y));
        }
        return java.util.Optional.empty();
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
        renderTabIcons(g);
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
        if (menu.patterns()) {
            renderEncoderBg(g);
        }
        if (tab == Tab.JOBS && craftKey == null) {
            renderJobs(g);
        }
        for (int i = 0; i < ROWS * COLS && tab != Tab.JOBS && craftKey == null; i++) {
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
                if (e.amount() == 0) {
                    g.pose().pushPose();
                    g.pose().translate(0, 0, 200);
                    g.pose().scale(0.5f, 0.5f, 1);
                    String craft = Component.translatable("gui.rackmount.craft.short").getString();
                    g.drawString(font, craft, (x + 17) * 2 - font.width(craft), (y + 12) * 2, 0xFFFFFF80, true);
                    g.pose().popPose();
                } else {
                    g.renderItemDecorations(font, stack, x, y, Panels.compact(e.amount()));
                }
            } else if (e.fluid() != null) {
                renderFluid(g, e.fluid(), x, y);
                drawCount(g, Panels.compact(e.amount() / 1_000) + "B", x, y);
            } else {
                renderChemical(g, e.chemical(), x, y);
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
        if (craftKey != null) {
            renderCraftPanel(g);
        }
    }

    private void renderJobs(GuiGraphics g) {
        List<CraftingPayloads.Job> jobs = menu.jobs();
        for (int row = 0; row < ROWS; row++) {
            int index = scrollRow + row;
            int x = leftPos + GRID_X;
            int y = topPos + GRID_Y + row * 18;
            g.fill(x - 1, y - 1, x + COLS * 18 - 1, y + 17, 0xFF8B8B8B);
            if (index >= jobs.size()) {
                continue;
            }
            CraftingPayloads.Job job = jobs.get(index);
            g.renderItem(job.target().toStack(1), x, y);
            g.drawString(font, font.plainSubstrByWidth(Panels.compact(job.amount()) + "× "
                    + job.target().toStack(1).getHoverName().getString(), COLS * 18 - 32), x + 19, y, 0xFFFFFFFF, true);
            String status = Component.translatable("gui.rackmount.job.status." + jobStatus(job.status())).getString();
            String progress = job.done() + "/" + job.total();
            g.drawString(font, font.plainSubstrByWidth(progress + "  " + status, COLS * 18 - 32), x + 19, y + 9, 0xFF303030, false);
            g.drawString(font, "×", x + COLS * 18 - 9, y + 4, 0xFFFF6060, true);
        }
        if (jobs.isEmpty()) {
            g.drawCenteredString(font, Component.translatable("gui.rackmount.job.none"), leftPos + GRID_X + COLS * 9,
                    topPos + GRID_Y + ROWS * 9 - 4, 0xFFE0E0E0);
        }
    }

    private static final String[] JOB_STATUS = {"running", "waiting_machines", "waiting_compute", "stuck", "returning"};

    private static String jobStatus(int ordinal) {
        return ordinal >= 0 && ordinal < JOB_STATUS.length ? JOB_STATUS[ordinal] : "running";
    }

    private void renderCraftPanel(GuiGraphics g) {
        int x = leftPos + OVERLAY_X;
        int y = topPos + OVERLAY_Y;
        Panels.panel(g, x, y, OVERLAY_W, OVERLAY_H);
        g.renderItem(craftKey.toStack(1), x + 6, y + 6);
        g.drawString(font, font.plainSubstrByWidth(Component.translatable("gui.rackmount.craft.title",
                craftKey.toStack(1).getHoverName()).getString(), OVERLAY_W - 32), x + 26, y + 10, Panels.TEXT, false);
        CraftingPayloads.Preview p = currentPreview();
        int line = y + 48;
        if (p == null) {
            if (requested >= 0) {
                g.drawString(font, Component.translatable("gui.rackmount.craft.planning"), x + 8, line, Panels.TEXT, false);
            }
            return;
        }
        CraftPlan.Status status = CraftPlan.Status.values()[Math.clamp(p.status(), 0, CraftPlan.Status.values().length - 1)];
        int color = status == CraftPlan.Status.OK && p.compute() ? 0xFF207020 : 0xFFA02020;
        Component head = status == CraftPlan.Status.OK && !p.compute()
                ? Component.translatable("gui.rackmount.craft.no_compute", Panels.compact(p.jobSize()))
                : Component.translatable("gui.rackmount.craft.status." + status.name().toLowerCase(Locale.ROOT));
        g.drawString(font, font.plainSubstrByWidth(head.getString(), OVERLAY_W - 16), x + 8, line, color, false);
        line += 11;
        int shown = 0;
        for (CraftingPayloads.Row row : p.rows()) {
            if (shown == 3) {
                g.drawString(font, "…", x + 8, line, Panels.TEXT, false);
                line += 10;
                break;
            }
            List<String> parts = new ArrayList<>();
            if (row.fromStorage() > 0) {
                parts.add(Component.translatable("gui.rackmount.craft.take", Panels.compact(row.fromStorage())).getString());
            }
            if (row.crafted() > 0) {
                parts.add(Component.translatable("gui.rackmount.craft.make", Panels.compact(row.crafted())).getString());
            }
            if (row.missing() > 0) {
                parts.add(Component.translatable("gui.rackmount.craft.missing", Panels.compact(row.missing())).getString());
            }
            String text = row.key().toStack(1).getHoverName().getString() + ": " + String.join(", ", parts);
            g.drawString(font, font.plainSubstrByWidth(text, OVERLAY_W - 16), x + 8, line,
                    row.missing() > 0 ? 0xFFA02020 : Panels.TEXT, false);
            line += 10;
            shown++;
        }
        for (String target : p.missingTargets()) {
            if (line > y + OVERLAY_H - 30) {
                break;
            }
            g.drawString(font, font.plainSubstrByWidth(Component.translatable("gui.rackmount.craft.missing_machine",
                    targetName(target)).getString(), OVERLAY_W - 16), x + 8, line, 0xFFA02020, false);
            line += 10;
        }
    }

    /** {@code type:<id>} or {@code handler:<id>} as a name. */
    private static String targetName(String target) {
        if (target.startsWith("type:")) {
            ServerType type = ServerTypes.client().get(net.minecraft.resources.ResourceLocation.tryParse(target.substring(5)));
            if (type != null) {
                return BuiltInRegistries.ITEM.get(type.machineItem()).getDescription().getString();
            }
        }
        if (target.startsWith("handler:")) {
            return Component.translatable("gui.rackmount.craft.assembler").getString();
        }
        return target;
    }

    private void renderEncoderBg(GuiGraphics g) {
        int x = leftPos + TerminalMenu.ENCODER_X;
        int y = topPos + TerminalMenu.ENCODER_Y;
        for (int i = 0; i < TerminalMenu.GHOST_INPUTS; i++) {
            Panels.slot(g, x - 1 + (i % 3) * 18, y - 1 + (i / 3) * 18);
        }
        for (int i = 0; i < TerminalMenu.GHOST_OUTPUTS; i++) {
            Panels.slot(g, leftPos + TerminalMenu.OUTPUT_X - 1, y - 1 + i * 18);
        }
        g.drawString(font, "→", x + 56, y + 22, Panels.TEXT, false);
        Panels.slot(g, x - 1, topPos + TerminalMenu.BLANK_Y - 1);
        Panels.slot(g, leftPos + TerminalMenu.OUTPUT_X - 1, topPos + TerminalMenu.BLANK_Y - 1);
        if (menu.processing()) {
            String name = menu.selectedType().map(id -> ServerTypes.client().get(id))
                    .map(t -> BuiltInRegistries.ITEM.get(t.machineItem()).getDescription().getString())
                    .orElse(Component.translatable("gui.rackmount.pattern.no_type").getString());
            g.drawCenteredString(font, font.plainSubstrByWidth(name, 74), leftPos + 247, topPos + 22, 0xFFFFFFFF);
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

    private void renderChemical(GuiGraphics g, ChemicalKey key, int x, int y) {
        TextureAtlasSprite sprite = minecraft.getTextureAtlas(InventoryMenu.BLOCK_ATLAS).apply(ChemicalBridge.get().icon(key));
        int tint = ChemicalBridge.get().tint(key);
        g.blit(x, y, 0, 16, 16, sprite, ((tint >> 16) & 0xFF) / 255f, ((tint >> 8) & 0xFF) / 255f, (tint & 0xFF) / 255f, 1f);
    }

    private void drawCount(GuiGraphics g, String text, int x, int y) {
        g.pose().pushPose();
        g.pose().translate(0, 0, 200);
        g.drawString(font, text, x + 17 - font.width(text), y + 9, 0xFFFFFFFF, true);
        g.pose().popPose();
    }

    @Override
    protected void renderLabels(GuiGraphics g, int mouseX, int mouseY) {
        g.drawString(font, font.plainSubstrByWidth(title.getString(), 96 - 2 - titleLabelX), titleLabelX, titleLabelY,
                Panels.TEXT, false);
        g.drawString(font, playerInventoryTitle, inventoryLabelX, inventoryLabelY, Panels.TEXT, false);
        String count = tab == Tab.JOBS
                ? Panels.compact(menu.jobs().size()) + " " + Component.translatable("gui.rackmount.terminal.job_count").getString()
                : Panels.compact(entries.size()) + " " + Component.translatable(switch (tab) {
                    case FLUIDS -> "gui.rackmount.terminal.fluid_types";
                    case CHEMICALS -> "gui.rackmount.terminal.chemical_types";
                    default -> "gui.rackmount.terminal.item_types";
                }).getString();
        g.drawString(font, count, 187 - font.width(count), inventoryLabelY, Panels.TEXT, false);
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
            if (e.craftable()) {
                lines.add(Component.translatable("gui.rackmount.craft.hint").withStyle(ChatFormatting.YELLOW));
            }
        } else if (e.chemical() != null) {
            lines.add(ChemicalBridge.get().name(e.chemical()));
            lines.add(Component.translatable("gui.rackmount.terminal.stored_mb", String.format("%,d", e.amount()))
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
        if (craftKey != null) {
            double x = mouseX - leftPos - OVERLAY_X;
            double y = mouseY - topPos - OVERLAY_Y;
            if (x >= 0 && x < OVERLAY_W && y >= 0 && y < OVERLAY_H) {
                for (var child : children()) {
                    if (child.mouseClicked(mouseX, mouseY, button)) {
                        setFocused(child);
                        return true;
                    }
                }
                return true; // the panel covers the grid
            }
        }
        if (tab == Tab.JOBS && inGrid(mouseX, mouseY)) {
            int row = (int) ((mouseY - topPos - GRID_Y) / 18);
            int index = scrollRow + row;
            boolean onCross = mouseX - leftPos - GRID_X >= COLS * 18 - 12;
            if (onCross && index < menu.jobs().size() && button == 0) {
                PacketDistributor.sendToServer(new CraftingPayloads.Cancel(menu.containerId, menu.jobs().get(index).id()));
            }
            return true;
        }
        if (inGrid(mouseX, mouseY) && button == 2 && tab == Tab.ITEMS) {
            Entry e = entryAt(mouseX, mouseY);
            if (e != null && e.craftable()) {
                openCraft(e.item());
            }
            return true;
        }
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
        if (tab == Tab.FLUIDS || tab == Tab.CHEMICALS) {
            if (!carrying) {
                return;
            }
            if (entry != null && button == 0) {
                PacketDistributor.sendToServer(entry.fluid() != null
                        ? new TerminalFillPayload(menu.containerId, entry.fluid())
                        : new TerminalFillChemicalPayload(menu.containerId, entry.chemical()));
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
        if (entry.amount() == 0 && entry.craftable()) {
            openCraft(entry.item());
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
        if (craftKey != null) {
            if (keyCode == InputConstants.KEY_ESCAPE) {
                closeCraft();
                return true;
            }
            if (keyCode == InputConstants.KEY_RETURN || keyCode == InputConstants.KEY_NUMPADENTER) {
                if (currentPreview() != null && startButton.active) {
                    sendStart();
                } else {
                    sendRequest();
                }
                return true;
            }
            if (amountBox.isFocused()) {
                amountBox.keyPressed(keyCode, scanCode, modifiers);
                return true;
            }
        }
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
