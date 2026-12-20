package com.rheinmetal.tianshu.mc.ui.settings;

import com.rheinmetal.tianshu.client.api.text.UiText;
import com.rheinmetal.tianshu.client.settings.layout.ScrollState;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

/** One option picker for the settings page and its modal layers. */
final class SettingsSelectionPanel<T> {
    private static final int ENTRY_HEIGHT = 18;
    private static final int PADDING = 6;
    private static final int MAX_VISIBLE = 10;
    private static final int MAX_WIDTH = 190;
    private static final int BACKGROUND = 0xF0101010;
    private static final int BORDER = 0xFF808080;
    private static final int HOVER_BG = 0x40FFFFFF;
    private static final int SELECTED_COLOR = 0xFFFFFFA0;
    private static final int NORMAL_COLOR = 0xFFE0E0E0;

    private final UiText title;
    private final List<T> values;
    private final T selected;
    private final Function<T, UiText> labeler;
    private final Consumer<T> onSelect;
    private int scrollOffset;
    private boolean initialPositionResolved;
    private final Runnable dismiss;
    private final SettingsScrollbar.Drag scrollbarDrag;

    SettingsSelectionPanel(UiText title, List<T> values, T selected, Function<T, UiText> labeler,
                           Consumer<T> onSelect, Runnable dismiss, SettingsScrollbar.Drag scrollbarDrag) {
        this.dismiss = dismiss;
        this.scrollbarDrag = scrollbarDrag;
        this.title = title == null ? UiText.literal("") : title;
        this.values = values == null ? List.of() : List.copyOf(values);
        this.selected = selected;
        this.labeler = labeler == null ? value -> UiText.literal(String.valueOf(value)) : labeler;
        this.onSelect = onSelect == null ? value -> {} : onSelect;
    }

    void render(GuiGraphicsExtractor guiGraphics, Font font, int screenWidth, int screenHeight, int mouseX, int mouseY) {
        PanelLayout layout = currentLayout(font.lineHeight, screenWidth, screenHeight);
        int entryY = layout.entryY();
        int contentLeft = Math.min(layout.x() + 1, layout.x() + layout.width());
        int clipBottom = Math.max(entryY, layout.y() + layout.height() - 1);
        guiGraphics.nextStratum();
        guiGraphics.fill(0, 0, screenWidth, screenHeight, 0x66000000);
        guiGraphics.fill(layout.x(), layout.y(), layout.x() + layout.width(), layout.y() + layout.height(), BACKGROUND);
        guiGraphics.outline(layout.x(), layout.y(), layout.width(), layout.height(), BORDER);
        guiGraphics.enableScissor(layout.x(), layout.y(), layout.x() + layout.width(), entryY);
        try {
            guiGraphics.centeredText(font, UiTexts.toComponent(title), layout.x() + layout.width() / 2,
                    layout.y() + PADDING, 0xFFFFFFFF);
        } finally {
            guiGraphics.disableScissor();
        }
        SettingsScrollbar bar = scrollbar(layout);
        int contentRight = Math.max(contentLeft, bar.contentRight());
        guiGraphics.enableScissor(contentLeft, entryY, contentRight, clipBottom);
        try {
            for (int i = 0; i < layout.visibleCount(); i++) {
                int idx = i + scrollOffset;
                if (idx >= values.size()) {
                    break;
                }
                T value = values.get(idx);
                Component label = UiTexts.toComponent(labeler.apply(value));
                boolean selectedValue = value != null && value.equals(selected);
                int rowY = entryY + i * ENTRY_HEIGHT;
                boolean hovered = mouseX >= contentLeft && mouseX < contentRight
                        && mouseY >= rowY && mouseY < rowY + ENTRY_HEIGHT;
                if (hovered) {
                    guiGraphics.fill(contentLeft, rowY, Math.max(contentLeft, layout.x() + layout.width() - 1),
                            rowY + ENTRY_HEIGHT, HOVER_BG);
                }
                guiGraphics.text(font, label, layout.x() + PADDING + 4,
                        rowY + (ENTRY_HEIGHT - font.lineHeight) / 2,
                        selectedValue ? SELECTED_COLOR : NORMAL_COLOR, false);
            }
        } finally {
            guiGraphics.disableScissor();
        }
        bar.draw(guiGraphics);
    }

    void mouseClicked(Font font, int screenWidth, int screenHeight, double mouseX, double mouseY) {
        PanelLayout layout = currentLayout(font.lineHeight, screenWidth, screenHeight);
        int entryY = layout.entryY();
        SettingsScrollbar bar = scrollbar(layout);
        if (scrollbarDrag.press(bar, mouseX, mouseY, offset -> scrollOffset = offset)) return;
        if (mouseX >= layout.x() + 1 && mouseX < bar.contentRight()
                && mouseY >= entryY && mouseY < entryY + layout.visibleCount() * ENTRY_HEIGHT) {
            int idx = (int) ((mouseY - entryY) / ENTRY_HEIGHT) + scrollOffset;
            if (idx >= 0 && idx < values.size()) {
                dismiss.run();
                onSelect.accept(values.get(idx));
            }
            return;
        }
        if (mouseX < layout.x() || mouseX >= layout.x() + layout.width()
                || mouseY < layout.y() || mouseY >= layout.y() + layout.height()) {
            dismiss.run();
        }
    }

    void mouseScrolled(Font font, int screenWidth, int screenHeight, double scrollY) {
        scrollOffset -= (int) Math.signum(scrollY);
        clampScroll(currentLayout(font.lineHeight, screenWidth, screenHeight).visibleCount());
    }

    private SettingsScrollbar scrollbar(PanelLayout layout) {
        return new SettingsScrollbar(layout.x() + layout.width() - 1, layout.entryY(),
                layout.visibleCount() * ENTRY_HEIGHT,
                new ScrollState(scrollOffset, values.size(), layout.visibleCount()));
    }

    private void clampScroll(int visibleCount) {
        int maxScroll = Math.max(0, values.size() - visibleCount);
        scrollOffset = Math.max(0, Math.min(scrollOffset, maxScroll));
    }

    private PanelLayout currentLayout(int lineHeight, int screenWidth, int screenHeight) {
        PanelLayout layout = layout(lineHeight, screenWidth, screenHeight, values.size());
        if (!initialPositionResolved && (layout.visibleCount() > 0 || values.isEmpty())) {
            int selectedIndex = values.indexOf(selected);
            if (selectedIndex >= 0 && layout.visibleCount() > 0) {
                scrollOffset = Math.max(0, selectedIndex - layout.visibleCount() / 2);
            }
            initialPositionResolved = true;
        }
        clampScroll(layout.visibleCount());
        return layout;
    }

    static PanelLayout layout(int lineHeight, int screenWidth, int screenHeight, int valueCount) {
        int availableWidth = Math.max(1, screenWidth - PADDING * 2);
        int width = Math.min(MAX_WIDTH, availableWidth);
        int availableHeight = Math.max(1, screenHeight - PADDING * 2);
        int titleHeight = Math.min(Math.max(1, lineHeight) + PADDING * 2, availableHeight);
        int rowsHeight = Math.max(0, availableHeight - titleHeight - PADDING);
        int visibleCount = Math.min(Math.min(MAX_VISIBLE, Math.max(0, valueCount)), rowsHeight / ENTRY_HEIGHT);
        int height = Math.min(availableHeight, titleHeight + visibleCount * ENTRY_HEIGHT + PADDING);
        int x = Math.max(0, (screenWidth - width) / 2);
        int y = Math.max(0, (screenHeight - height) / 2);
        return new PanelLayout(x, y, width, height, titleHeight, visibleCount);
    }

    record PanelLayout(int x, int y, int width, int height, int titleHeight, int visibleCount) {
        int entryY() {
            return y + titleHeight;
        }
    }
}
