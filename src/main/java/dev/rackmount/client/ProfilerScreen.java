package dev.rackmount.client;

import dev.rackmount.packet.ProfilerPayload;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * The profiler (DESIGN.md §16.5, {@code /rackmount profiler}): every network with its size, ports,
 * cost and the time it costs the main thread and its own thread, refreshed by the server while
 * open. Click a column to sort by it (again to reverse); click a running network to fill in
 * {@code /rackmount network <id> info}.
 */
public final class ProfilerScreen extends Screen {

    private static final int ROW_H = 11;
    private static final int TOP = 46;
    private static final int WHITE = 0xFFFFFFFF;
    private static final int DIM = 0xFF707070;
    private static final int WARN = 0xFFAA2222;

    /** One column: header key, width, text, sort key. */
    private record Column(String key, int width, Function<ProfilerPayload.Row, String> text,
                          Comparator<ProfilerPayload.Row> order) {
    }

    private static final List<Column> COLUMNS = List.of(
            new Column("id", 34, r -> r.id() == 0 ? "-" : "#" + r.id(), Comparator.comparingLong(ProfilerPayload.Row::id)),
            new Column("where", 130, r -> shortDim(r.dimension().getPath()) + " " + r.pos().toShortString(),
                    Comparator.comparing((ProfilerPayload.Row r) -> r.dimension().toString())
                            .thenComparing(ProfilerPayload.Row::pos)),
            new Column("size", 34, r -> Integer.toString(r.size()), Comparator.comparingInt(ProfilerPayload.Row::size)),
            new Column("ports", 50, r -> r.portsUsed() + "/" + r.portsCapacity(),
                    Comparator.comparingLong(ProfilerPayload.Row::portsUsed)),
            new Column("cost", 44, r -> Panels.compact(r.cost()), Comparator.comparingLong(ProfilerPayload.Row::cost)),
            new Column("main", 64, r -> ms(r.mainMean()) + "/" + ms(r.mainPeak()),
                    Comparator.comparingLong(ProfilerPayload.Row::mainMean)),
            new Column("net", 64, r -> ms(r.netMean()) + "/" + ms(r.netPeak()),
                    Comparator.comparingLong(ProfilerPayload.Row::netMean)),
            new Column("dropped", 44, r -> Long.toString(r.ticksDropped()),
                    Comparator.comparingLong(ProfilerPayload.Row::ticksDropped)));

    private ProfilerPayload data;
    private final List<ProfilerPayload.Row> rows = new ArrayList<>();
    /** Sorted column; -1 keeps the server's order (busiest first). */
    private int sortColumn = -1;
    private boolean descending = true;
    private int scroll;

    public ProfilerScreen(ProfilerPayload data) {
        super(Component.translatable("gui.rackmount.profiler"));
        update(data);
    }

    void update(ProfilerPayload payload) {
        this.data = payload;
        rows.clear();
        rows.addAll(payload.rows());
        if (sortColumn >= 0) {
            Comparator<ProfilerPayload.Row> c = COLUMNS.get(sortColumn).order();
            rows.sort(descending ? c.reversed() : c);
        }
        scroll = Math.max(0, Math.min(scroll, maxScroll()));
    }

    private int tableWidth() {
        return COLUMNS.stream().mapToInt(Column::width).sum();
    }

    private int left() {
        return (width - tableWidth()) / 2;
    }

    private int visibleRows() {
        return Math.max(1, (height - TOP - 16) / ROW_H);
    }

    private int maxScroll() {
        return Math.max(0, rows.size() - visibleRows());
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        super.render(g, mouseX, mouseY, partialTick);
        int x0 = left();
        int w = tableWidth();
        Panels.panel(g, x0 - 6, 6, w + 12, height - 12);
        g.drawString(font, title, x0, 12, Panels.TEXT, false);
        g.drawString(font, Component.translatable("gui.rackmount.profiler.summary", ms(data.mainMean()), ms(data.mainPeak()),
                data.threads(), data.queued(), data.rows().size()), x0, 23, Panels.TEXT, false);
        int x = x0;
        for (int i = 0; i < COLUMNS.size(); i++) {
            Column c = COLUMNS.get(i);
            String head = Component.translatable("gui.rackmount.profiler.col." + c.key()).getString()
                    + (i == sortColumn ? (descending ? " \u25bc" : " \u25b2") : "");
            g.drawString(font, head, x + 2, TOP - 11, Panels.TEXT, false);
            x += c.width();
        }
        g.fill(x0, TOP - 2, x0 + w, height - 14, 0xFF8B8B8B);
        int end = Math.min(rows.size(), scroll + visibleRows());
        for (int i = scroll; i < end; i++) {
            ProfilerPayload.Row r = rows.get(i);
            int y = TOP + (i - scroll) * ROW_H;
            if (mouseY >= y - 1 && mouseY < y + ROW_H - 1 && mouseX >= x0 && mouseX < x0 + w) {
                g.fill(x0, y - 1, x0 + w, y + ROW_H - 1, 0xFF6F6F9F);
            }
            int color = r.id() == 0 ? DIM : r.ticksDropped() > 0 || !r.online() ? WARN : WHITE;
            x = x0;
            for (Column c : COLUMNS) {
                g.drawString(font, font.plainSubstrByWidth(c.text().apply(r), c.width() - 4), x + 2, y, color, true);
                x += c.width();
            }
        }
        if (rows.isEmpty()) {
            g.drawString(font, Component.translatable("gui.rackmount.profiler.none"), x0 + 2, TOP, WHITE, true);
        }
        g.drawString(font, Component.translatable("gui.rackmount.profiler.hint"), x0, height - 12 + 1 - 9, Panels.TEXT, false);
    }

    @Override
    public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        renderTransparentBackground(g);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        int x0 = left();
        if (mouseY >= TOP - 12 && mouseY < TOP - 2) {
            int x = x0;
            for (int i = 0; i < COLUMNS.size(); i++) {
                if (mouseX >= x && mouseX < x + COLUMNS.get(i).width()) {
                    descending = sortColumn != i || !descending;
                    sortColumn = i;
                    update(data);
                    return true;
                }
                x += COLUMNS.get(i).width();
            }
        }
        int row = (int) Math.floor((mouseY - TOP + 1) / ROW_H) + scroll;
        if (mouseY >= TOP - 1 && row >= scroll && row < Math.min(rows.size(), scroll + visibleRows())
                && mouseX >= x0 && mouseX < x0 + tableWidth() && rows.get(row).id() != 0 && minecraft != null) {
            minecraft.setScreen(new ChatScreen("/rackmount network " + rows.get(row).id() + " info"));
            return true;
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        scroll = Math.max(0, Math.min(maxScroll(), scroll - (int) Math.signum(scrollY) * 3));
        return true;
    }

    @Override
    public void removed() {
        PacketDistributor.sendToServer(new ProfilerPayload.Closed());
        super.removed();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private static String ms(long nanos) {
        return String.format(Locale.ROOT, "%.2f", nanos / 1_000_000.0);
    }

    private static String shortDim(String path) {
        return switch (path) {
            case "overworld" -> "OW";
            case "the_nether" -> "Nether";
            case "the_end" -> "End";
            default -> path;
        };
    }
}
