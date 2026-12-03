package dev.fantasyfeudalism.questboard;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.entity.player.Inventory;
import net.neoforged.neoforge.network.PacketDistributor;

final class QuestBoardScreen extends AbstractContainerScreen<QuestMenu> {
    private static final int SHELL = 0xffc6c6c6;
    private static final int FRAME = 0xff373737;
    private static final int TEXT = 0xff252525;
    private static final int MUTED = 0xff505050;
    private static final int ROW_HEIGHT = 18;
    private static final int LINE_HEIGHT = 11;
    private static final int TAB_Y = 20;
    private static final int DETAIL_TAB_Y = 74;
    private static final int BODY_BOTTOM = 191;
    private static final int NOTICE_Y = 192;
    private static final int FOOTER_Y = 207;
    private QuestBoardView drawn;
    private int scrollLine;
    private List<FormattedCharSequence> description = List.of();

    QuestBoardScreen(QuestMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        imageWidth = 306;
        imageHeight = 229;
    }

    @Override
    protected void init() {
        super.init();
        drawn = null;
        updatePage();
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        updatePage();
        super.render(graphics, mouseX, mouseY, partialTick);
        if (drawn == null) return;
        if (!drawn.preview().isEmpty() && inside(mouseX, mouseY, 271, 53, 24, 20)) {
            graphics.renderTooltip(font, drawn.preview(), mouseX, mouseY);
        }
        int row = (mouseY - topPos - bodyY()) / ROW_HEIGHT;
        if (inside(mouseX, mouseY, 12, bodyY(), imageWidth - 24, Math.min(BODY_BOTTOM - bodyY(), drawn.rows().size() * ROW_HEIGHT))
                && row >= 0 && row < drawn.rows().size()) {
            var entry = drawn.rows().get(row);
            int width = titleWidth(entry);
            if (font.width(entry.title()) > width && inside(mouseX, mouseY, 12, bodyY() + row * ROW_HEIGHT, width + 8, 17)) {
                graphics.renderTooltip(font, font.split(Component.literal(entry.title()), 210), mouseX, mouseY);
            }
        }
        if (!drawn.notice().isBlank() && inside(mouseX, mouseY, 11, NOTICE_Y, imageWidth - 22, 13)) {
            graphics.renderTooltip(font, font.split(Component.literal(drawn.notice()), 210), mouseX, mouseY);
        }
    }

    private void updatePage() {
        var current = menu.view();
        if (current == null || current == drawn) return;
        boolean samePage = drawn != null && current.page() == drawn.page() && current.section() == drawn.section()
                && current.heading().equals(drawn.heading()) && current.pageNumber() == drawn.pageNumber();
        if (!samePage) scrollLine = 0;
        if (!samePage || !current.description().equals(drawn.description())) {
            var lines = new ArrayList<FormattedCharSequence>();
            for (String part : current.description().split("\\R", -1)) {
                if (part.isEmpty()) lines.add(FormattedCharSequence.EMPTY);
                else lines.addAll(font.split(Component.literal(part), imageWidth - 46));
            }
            description = current.description().isBlank() ? List.of() : List.copyOf(lines);
        }
        boolean rebuild = drawn == null || current.revision() != drawn.revision() || !current.tabs().equals(drawn.tabs())
                || !current.actions().equals(drawn.actions());
        drawn = current;
        scrollLine = Math.clamp(scrollLine, 0, maxScroll());
        if (rebuild) {
            clearWidgets();
            layoutButtons();
        }
    }

    private void layoutButtons() {
        distribute(drawn.tabs(), 8, TAB_Y, imageWidth - 16, 19);
        if (!drawn.sections().isEmpty()) distribute(drawn.sections(), 11, DETAIL_TAB_Y, imageWidth - 22, 17);

        for (int i = 0; i < drawn.rows().size(); i++) {
            var row = drawn.rows().get(i);
            if (row.button() == null) continue;
            int y = bodyY() + i * ROW_HEIGHT;
            if (row.target() == 0) {
                boolean active = row.button().id() >= 0;
                int rowWidth = titleWidth(row) + 8;
                add(row.button(), 12, y, rowWidth, 16,
                        new QuestBoardView.Button(row.button().id(), abbreviate(row.title(), rowWidth - 10),
                                active ? "" : row.button().help()));
            } else add(row.button(), imageWidth - 70, y, 56, 16, row.button());
        }

        if (drawn.back() != null) add(drawn.back(), 8, FOOTER_Y, 43, 17, drawn.back());
        if (drawn.previous() != null) add(drawn.previous(), imageWidth - 70, FOOTER_Y, 16, 17, drawn.previous());
        if (drawn.next() != null) add(drawn.next(), imageWidth - 24, FOOTER_Y, 16, 17, drawn.next());
        int actionLeft = drawn.back() == null ? 8 : 54;
        int actionRight = imageWidth - (drawn.pageCount() > 1 ? 73 : 8);
        distribute(drawn.actions(), actionLeft, FOOTER_Y, actionRight - actionLeft, 17);
    }

    private void distribute(List<QuestBoardView.Button> buttons, int x, int y, int width, int height) {
        if (buttons.isEmpty()) return;
        int unit = (width - 3 * (buttons.size() - 1)) / buttons.size();
        for (int i = 0; i < buttons.size(); i++) {
            var spec = buttons.get(i);
            var display = new QuestBoardView.Button(spec.id(), abbreviate(spec.label(), unit - 6),
                    spec.help().isBlank() && font.width(spec.label()) > unit - 6 ? spec.label() : spec.help());
            add(spec, x + i * (unit + 3), y, unit, height, display);
        }
    }

    private void add(QuestBoardView.Button command, int x, int y, int width, int height, QuestBoardView.Button display) {
        int revision = drawn.revision();
        var builder = Button.builder(Component.literal(display.label()), ignored ->
                PacketDistributor.sendToServer(new QuestBoardView.Click(menu.containerId, revision, command.id())))
                .bounds(leftPos + x, topPos + y, width, height);
        if (!display.help().isBlank()) builder.tooltip(Tooltip.create(Component.literal(display.help())));
        var button = addRenderableWidget(builder.build());
        button.active = command.id() >= 0;
    }

    @Override
    protected void renderBg(GuiGraphics graphics, float partialTick, int mouseX, int mouseY) {
        int x = leftPos;
        int y = topPos;
        graphics.fill(x, y, x + imageWidth, y + imageHeight, FRAME);
        graphics.fill(x + 1, y + 1, x + imageWidth - 1, y + imageHeight - 1, SHELL);
        graphics.fill(x + 1, y + 1, x + imageWidth - 1, y + 2, 0xffffffff);
        graphics.fill(x + 8, y + 44, x + imageWidth - 8, y + 192, 0xff8b8b8b);
        graphics.fill(x + 9, y + 45, x + imageWidth - 9, y + 191, 0xffdedede);
        if (drawn == null) return;
        if (!drawn.preview().isEmpty()) {
            graphics.fill(x + 272, y + 53, x + 294, y + 73, 0xff8b8b8b);
            graphics.renderFakeItem(drawn.preview(), x + 275, y + 55);
        }
        for (int i = 0; i < drawn.rows().size(); i++) {
            var row = drawn.rows().get(i);
            int ry = y + bodyY() + i * ROW_HEIGHT;
            if (row.button() == null || row.target() > 0) {
                graphics.fill(x + 12, ry, x + imageWidth - 12, ry + 16, i % 2 == 0 ? 0xffc7c7c7 : 0xffd2d2d2);
            }
            if (row.target() > 0 && drawn.page() == QuestBoardView.Page.LOG) {
                int start = x + 13;
                int end = x + imageWidth - (row.button() == null ? 13 : 74);
                int progress = (int) ((long) (end - start) * row.progress() / row.target());
                graphics.fill(start, ry + 14, end, ry + 16, 0xffa2a2a2);
                graphics.fill(start, ry + 14, start + progress, ry + 16, 0xff4c7849);
            }
        }
        if (maxScroll() > 0) {
            int start = y + bodyY();
            int available = visibleLines() * LINE_HEIGHT;
            int handle = Math.max(7, available * visibleLines() / description.size());
            int offset = (available - handle) * scrollLine / maxScroll();
            graphics.fill(x + imageWidth - 18, start, x + imageWidth - 15, start + available, 0xffa0a0a0);
            graphics.fill(x + imageWidth - 18, start + offset, x + imageWidth - 15, start + offset + handle, FRAME);
        }
    }

    @Override
    protected void renderLabels(GuiGraphics graphics, int mouseX, int mouseY) {
        graphics.drawString(font, title, 8, 7, TEXT, false);
        if (drawn == null) {
            graphics.drawString(font, "Loading quests…", 14, 54, MUTED, false);
            return;
        }
        int headingWidth = drawn.preview().isEmpty() ? imageWidth - 28 : imageWidth - 46;
        graphics.drawString(font, abbreviate(drawn.heading(), headingWidth), 13, 50, TEXT, false);
        graphics.drawString(font, abbreviate(drawn.summary(), headingWidth), 13, 62, MUTED, false);
        for (int i = 0; i < drawn.rows().size(); i++) {
            var row = drawn.rows().get(i);
            int y = bodyY() + i * ROW_HEIGHT;
            if (row.button() == null || row.target() > 0) {
                graphics.drawString(font, abbreviate(row.title(), titleWidth(row)), 16, y + 4, TEXT, false);
            }
            String status = status(row);
            int end = row.button() != null && row.target() > 0 ? imageWidth - 74 : imageWidth - 16;
            int color = row.target() > 0 && row.progress() >= row.target() ? 0xff25552b : MUTED;
            graphics.drawString(font, status, end - font.width(status), y + 4, color, false);
        }
        for (int i = 0; i < visibleLines() && scrollLine + i < description.size(); i++) {
            graphics.drawString(font, description.get(scrollLine + i), 15, bodyY() + i * LINE_HEIGHT, TEXT, false);
        }
        if (!drawn.notice().isBlank()) {
            graphics.fill(11, NOTICE_Y, imageWidth - 11, NOTICE_Y + 13, 0xfff0ddbb);
            graphics.drawString(font, abbreviate(drawn.notice(), imageWidth - 29), 14, NOTICE_Y + 2, TEXT, false);
        }
        if (drawn.pageCount() > 1) {
            String number = drawn.pageNumber() + "/" + drawn.pageCount();
            graphics.drawString(font, number, imageWidth - 39 - font.width(number) / 2, FOOTER_Y + 5, TEXT, false);
        }
    }

    @Override
    public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        if (vertical != 0 && maxScroll() > 0 && inside(x, y, 11, bodyY(), imageWidth - 22, BODY_BOTTOM - bodyY())) {
            return scroll(vertical > 0 ? -3 : 3);
        }
        return super.mouseScrolled(x, y, horizontal, vertical);
    }

    @Override
    public boolean keyPressed(int key, int scanCode, int modifiers) {
        if (key == org.lwjgl.glfw.GLFW.GLFW_KEY_PAGE_UP && maxScroll() > 0) return scroll(-visibleLines());
        if (key == org.lwjgl.glfw.GLFW.GLFW_KEY_PAGE_DOWN && maxScroll() > 0) return scroll(visibleLines());
        return super.keyPressed(key, scanCode, modifiers);
    }

    private boolean scroll(int lines) {
        scrollLine = Math.clamp(scrollLine + lines, 0, maxScroll());
        return true;
    }

    private int bodyY() { return drawn != null && drawn.section() != QuestBoardView.Section.LIST ? 96 : 76; }
    private int visibleLines() { return (BODY_BOTTOM - bodyY()) / LINE_HEIGHT; }
    private int maxScroll() { return Math.max(0, description.size() - visibleLines()); }

    private int titleWidth(QuestBoardView.Row row) {
        if (row.target() == 0) {
            int status = row.button() == null ? 0 : font.width(drawn.page() == QuestBoardView.Page.AVAILABLE
                    ? "Funded contract" : "Personal · Ready to turn in") + 9;
            return imageWidth - 31 - status;
        }
        int controls = row.button() == null ? 24 : 82;
        int progress = font.width(status(row));
        return imageWidth - controls - progress - 20;
    }

    private String status(QuestBoardView.Row row) {
        if (row.target() == 0) return row.summary();
        String count = drawn.page() == QuestBoardView.Page.AVAILABLE ? "×" + row.target() : row.progress() + "/" + row.target();
        return row.summary().isEmpty() ? count : count + " " + row.summary();
    }

    private String abbreviate(String text, int width) {
        return font.width(text) <= width ? text : font.plainSubstrByWidth(text, Math.max(0, width - font.width("…"))) + "…";
    }

    private boolean inside(double mouseX, double mouseY, int x, int y, int width, int height) {
        return mouseX >= leftPos + x && mouseY >= topPos + y && mouseX < leftPos + x + width && mouseY < topPos + y + height;
    }
}
