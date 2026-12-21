package dev.rackmount.client;

import dev.rackmount.content.menu.ControllerMenu;
import dev.rackmount.packet.GroupEditPayload;
import dev.rackmount.packet.GroupsPayload;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * The Controller screen (DESIGN.md §7.5): network summary, machine groups on the left, the chosen
 * group on the right (name, color, mode, members, Chain edges and their filters) and the Machine
 * Racks in no group. To add an edge, click the arrow of the first member, then of the second.
 * Click an edge's filter box with an item on the cursor to limit it to that item (empty cursor: any).
 */
public final class ControllerScreen extends AbstractContainerScreen<ControllerMenu> {

    private static final int ROW = 14;
    private static final int LIST_TOP = 48; // below three summary lines
    private static final int LIST_ROWS = 8;

    private record Hit(int x, int y, int w, int h, Runnable action) {
        boolean contains(double mx, double my) {
            return mx >= x && mx < x + w && my >= y && my < y + h;
        }
    }

    private final List<Hit> hits = new ArrayList<>();
    private int selectedGroup = -1;
    private long linkFrom = Long.MIN_VALUE;
    private int groupScroll;
    private int detailScroll;
    private EditBox name;

    public ControllerScreen(ControllerMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        imageWidth = 256;
        imageHeight = 256;
        inventoryLabelX = 48;
        inventoryLabelY = 163;
    }

    @Override
    protected void init() {
        super.init();
        addRenderableWidget(Button.builder(Component.translatable("gui.rackmount.controller.new_parallel"),
                b -> send(GroupEditPayload.Action.CREATE_PARALLEL, -1, 0, 0, "")).bounds(leftPos + 6, topPos + 168, 40, 14).build());
        addRenderableWidget(Button.builder(Component.translatable("gui.rackmount.controller.new_chain"),
                b -> send(GroupEditPayload.Action.CREATE_CHAIN, -1, 0, 0, "")).bounds(leftPos + 6, topPos + 184, 40, 14).build());
        name = new EditBox(font, leftPos + 104, topPos + LIST_TOP, 90, 12, Component.translatable("gui.rackmount.controller.name"));
        name.setMaxLength(32);
        addRenderableWidget(name);
        addRenderableWidget(Button.builder(Component.translatable("gui.rackmount.controller.rename"),
                b -> {
                    if (selectedGroup >= 0) {
                        send(GroupEditPayload.Action.RENAME, selectedGroup, 0, 0, name.getValue());
                    }
                }).bounds(leftPos + 198, topPos + LIST_TOP - 1, 50, 14).build());
    }

    private void send(GroupEditPayload.Action action, int group, long a, long b, String text) {
        PacketDistributor.sendToServer(new GroupEditPayload(menu.containerId, action, group, a, b, text));
    }

    private GroupsPayload.Group selected() {
        GroupsPayload view = menu.view();
        if (view == null) {
            return null;
        }
        for (GroupsPayload.Group g : view.groups()) {
            if (g.id() == selectedGroup) {
                return g;
            }
        }
        return null;
    }

    @Override
    protected void containerTick() {
        super.containerTick();
        GroupsPayload view = menu.view();
        if (view != null && selected() == null) {
            selectedGroup = view.groups().isEmpty() ? -1 : view.groups().get(0).id();
            GroupsPayload.Group g = selected();
            name.setValue(g == null ? "" : g.name());
        }
    }

    // ---- drawing ---------------------------------------------------------------------------------

    @Override
    protected void renderBg(GuiGraphics g, float partialTick, int mouseX, int mouseY) {
        Panels.panel(g, leftPos, topPos, imageWidth, imageHeight);
        g.fill(leftPos + 6, topPos + LIST_TOP - 2, leftPos + 98, topPos + LIST_TOP + LIST_ROWS * ROW + 2, 0xFF8B8B8B);
        g.fill(leftPos + 102, topPos + LIST_TOP + 14, leftPos + 250, topPos + 160, 0xFF8B8B8B);
        Panels.playerInventory(g, leftPos + 48, topPos + 174);
    }

    @Override
    protected void renderLabels(GuiGraphics g, int mouseX, int mouseY) {
        g.drawString(font, title, 8, 6, Panels.TEXT, false);
        g.drawString(font, playerInventoryTitle, inventoryLabelX, inventoryLabelY, Panels.TEXT, false);
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        super.render(g, mouseX, mouseY, partialTick);
        hits.clear();
        GroupsPayload view = menu.view();
        if (view == null) {
            g.drawString(font, Component.translatable("gui.rackmount.controller.loading"), leftPos + 8, topPos + 18, Panels.TEXT, false);
            renderTooltip(g, mouseX, mouseY);
            return;
        }
        int y = topPos + 16;
        for (Component line : view.summary()) {
            g.drawString(font, line, leftPos + 8, y, Panels.TEXT, false);
            y += 10;
        }
        renderGroups(g, view, mouseX, mouseY);
        GroupsPayload.Group sel = selected();
        renderDetail(g, view, sel, mouseX, mouseY);
        renderTooltip(g, mouseX, mouseY);
    }

    private void renderGroups(GuiGraphics g, GroupsPayload view, int mouseX, int mouseY) {
        List<GroupsPayload.Group> groups = view.groups();
        groupScroll = Math.clamp(groupScroll, 0, Math.max(0, groups.size() - LIST_ROWS));
        for (int i = 0; i < LIST_ROWS && i + groupScroll < groups.size(); i++) {
            GroupsPayload.Group grp = groups.get(i + groupScroll);
            int x = leftPos + 7;
            int y = topPos + LIST_TOP + i * ROW;
            if (grp.id() == selectedGroup) {
                g.fill(x, y, x + 90, y + ROW, 0xFF6F6F6F);
            }
            g.fill(x + 2, y + 3, x + 8, y + 11, 0xFF000000 | grp.color());
            String label = font.plainSubstrByWidth(grp.name().isEmpty() ? "#" + grp.id() : grp.name(), 62);
            g.drawString(font, label, x + 11, y + 3, grp.problem().isEmpty() ? 0xFFFFFFFF : 0xFFFF7070, false);
            g.drawString(font, grp.mode() == 0 ? "P" : "C", x + 82, y + 3, 0xFFE0E0E0, false);
            hits.add(new Hit(x, y, 90, ROW, () -> {
                selectedGroup = grp.id();
                linkFrom = Long.MIN_VALUE;
                detailScroll = 0;
                name.setValue(grp.name());
            }));
        }
    }

    private void renderDetail(GuiGraphics g, GroupsPayload view, GroupsPayload.Group sel, int mouseX, int mouseY) {
        int x = leftPos + 104;
        int top = topPos + LIST_TOP + 16;
        List<Drawer> lines = new ArrayList<>();
        if (sel != null) {
            // Header row: color, mode, delete.
            lines.add((Drawer) (gx, gy) -> {
                g.fill(gx, gy + 2, gx + 10, gy + 12, 0xFF000000 | sel.color());
                hits.add(new Hit(gx, gy, 10, ROW, () -> send(GroupEditPayload.Action.CYCLE_COLOR, sel.id(), 0, 0, "")));
                Component mode = Component.translatable(sel.mode() == 0 ? "gui.rackmount.controller.parallel" : "gui.rackmount.controller.chain");
                g.drawString(font, mode, gx + 14, gy + 3, 0xFFFFFFFF, false);
                hits.add(new Hit(gx + 14, gy, font.width(mode), ROW, () -> send(GroupEditPayload.Action.TOGGLE_MODE, sel.id(), 0, 0, "")));
                Component del = Component.translatable("gui.rackmount.controller.delete").withStyle(ChatFormatting.RED);
                g.drawString(font, del, gx + 142 - font.width(del), gy + 3, 0xFFFFFFFF, false);
                hits.add(new Hit(gx + 142 - font.width(del), gy, font.width(del), ROW, () -> {
                    send(GroupEditPayload.Action.DELETE, sel.id(), 0, 0, "");
                    selectedGroup = -1;
                }));
            });
            if (!sel.problem().isEmpty()) {
                lines.add((Drawer) (gx, gy) -> g.drawString(font, font.plainSubstrByWidth(Component.translatable(sel.problem(),
                        "?").getString(), 142), gx, gy + 3, 0xFFFF7070, false));
            }
            for (int i = 0; i < sel.members().size(); i++) {
                GroupsPayload.Rack m = sel.members().get(i);
                int index = i + 1;
                lines.add((Drawer) (gx, gy) -> {
                    g.renderItem(m.icon(), gx, gy - 1);
                    BlockPos p = BlockPos.of(m.pos());
                    g.drawString(font, "#" + index + " " + p.getX() + " " + p.getY() + " " + p.getZ(), gx + 18, gy + 3,
                            0xFFFFFFFF, false);
                    if (sel.mode() == 1) {
                        boolean from = linkFrom == m.pos();
                        g.drawString(font, "→", gx + 118, gy + 3, from ? 0xFFFFE060 : 0xFFE0E0E0, false);
                        hits.add(new Hit(gx + 116, gy, 10, ROW, () -> {
                            if (linkFrom == Long.MIN_VALUE) {
                                linkFrom = m.pos();
                            } else if (linkFrom == m.pos()) {
                                linkFrom = Long.MIN_VALUE;
                            } else {
                                send(GroupEditPayload.Action.ADD_EDGE, sel.id(), linkFrom, m.pos(), "");
                                linkFrom = Long.MIN_VALUE;
                            }
                        }));
                    }
                    g.drawString(font, "x", gx + 134, gy + 3, 0xFFFF7070, false);
                    hits.add(new Hit(gx + 132, gy, 10, ROW, () -> send(GroupEditPayload.Action.REMOVE_MEMBER, sel.id(), m.pos(), 0, "")));
                });
            }
            if (sel.mode() == 1) {
                for (GroupsPayload.Edge e : sel.edges()) {
                    lines.add((Drawer) (gx, gy) -> {
                        g.drawString(font, "#" + (indexOf(sel, e.from()) + 1) + " → #" + (indexOf(sel, e.to()) + 1),
                                gx + 4, gy + 3, 0xFFE0E0E0, false);
                        Panels.slot(g, gx + 60, gy - 2);
                        if (!e.filter().isEmpty()) {
                            g.renderItem(e.filter(), gx + 61, gy - 1);
                        } else {
                            g.drawString(font, "*", gx + 67, gy + 3, 0xFF404040, false);
                        }
                        hits.add(new Hit(gx + 60, gy - 2, 18, 18, () ->
                                send(GroupEditPayload.Action.SET_FILTER, sel.id(), e.from(), e.to(), "")));
                        g.drawString(font, "x", gx + 134, gy + 3, 0xFFFF7070, false);
                        hits.add(new Hit(gx + 132, gy, 10, ROW, () ->
                                send(GroupEditPayload.Action.REMOVE_EDGE, sel.id(), e.from(), e.to(), "")));
                    });
                }
            }
        }
        if (!view.ungrouped().isEmpty()) {
            lines.add((Drawer) (gx, gy) -> g.drawString(font, Component.translatable("gui.rackmount.controller.ungrouped"), gx, gy + 3,
                    0xFFE0E0E0, false));
            for (GroupsPayload.Rack r : view.ungrouped()) {
                lines.add((Drawer) (gx, gy) -> {
                    g.renderItem(r.icon(), gx, gy - 1);
                    BlockPos p = BlockPos.of(r.pos());
                    g.drawString(font, p.getX() + " " + p.getY() + " " + p.getZ(), gx + 18, gy + 3, 0xFFC0C0C0, false);
                    if (sel != null) {
                        g.drawString(font, "+", gx + 134, gy + 3, 0xFF70FF70, false);
                        hits.add(new Hit(gx + 132, gy, 10, ROW, () -> send(GroupEditPayload.Action.ADD_MEMBER, sel.id(), r.pos(), 0, "")));
                    }
                });
            }
        }
        int visible = (160 - LIST_TOP - 18) / ROW;
        detailScroll = Math.clamp(detailScroll, 0, Math.max(0, lines.size() - visible));
        for (int i = 0; i < visible && i + detailScroll < lines.size(); i++) {
            lines.get(i + detailScroll).at(x, top + i * ROW);
        }
    }

    private static int indexOf(GroupsPayload.Group g, long pos) {
        for (int i = 0; i < g.members().size(); i++) {
            if (g.members().get(i).pos() == pos) {
                return i;
            }
        }
        return -1;
    }

    @FunctionalInterface
    private interface Drawer {
        void at(int x, int y);
    }

    // ---- input -----------------------------------------------------------------------------------

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == 0) {
            for (Hit h : List.copyOf(hits)) {
                if (h.contains(mouseX, mouseY)) {
                    h.action().run();
                    return true;
                }
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        int step = scrollY > 0 ? -1 : 1;
        if (mouseX < leftPos + 100) {
            groupScroll += step;
        } else {
            detailScroll += step;
        }
        return true;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (name.isFocused() && name.canConsumeInput()) {
            if (keyCode == 257 || keyCode == 335) { // Enter
                if (selectedGroup >= 0) {
                    send(GroupEditPayload.Action.RENAME, selectedGroup, 0, 0, name.getValue());
                }
                name.setFocused(false);
                return true;
            }
            if (keyCode != 256) { // keep Escape closing the screen
                return name.keyPressed(keyCode, scanCode, modifiers);
            }
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }
}
