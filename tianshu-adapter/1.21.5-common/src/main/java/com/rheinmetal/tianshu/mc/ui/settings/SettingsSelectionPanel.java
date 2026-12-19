package com.rheinmetal.tianshu.mc.ui.settings;

import com.rheinmetal.tianshu.client.api.text.UiText;
import com.rheinmetal.tianshu.client.settings.layout.ScrollState;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

/** One option picker for the settings page and its modal layers. */
final class SettingsSelectionPanel<T> {
    private static final int ENTRY_HEIGHT = 18;
    private static final int PADDING = 6;
    private static final int MAX_VISIBLE = 10;
    private static final int WIDTH = 190;
    private static final int BACKGROUND = 0xF0101010;
    private static final int BORDER = 0xFF808080;
    private static final int HOVER_BG = 0x40FFFFFF;
    private static final int SELECTED_COLOR = 0xFFFFA0;
    private static final int NORMAL_COLOR = 0xE0E0E0;

    private final UiText title;
    private final List<T> values;
    private final T selected;
    private final Function<T, UiText> labeler;
    private final Consumer<T> onSelect;
    private int scrollOffset;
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
        scrollOffset = selected == null ? 0 : Math.max(0, this.values.indexOf(selected) - MAX_VISIBLE / 2);
    }

    void render(GuiGraphics guiGraphics, Font font, int screenWidth, int screenHeight, int mouseX, int mouseY) {
        int visibleCount = Math.min(MAX_VISIBLE, values.size());
        int titleHeight = font.lineHeight + PADDING * 2;
        int height = titleHeight + visibleCount * ENTRY_HEIGHT + PADDING;
        int x = (screenWidth - WIDTH) / 2;
        int y = (screenHeight - height) / 2;
        guiGraphics.pose().pushPose();
        guiGraphics.pose().translate(0.0F, 0.0F, 400.0F);
        try {
            guiGraphics.fill(0, 0, screenWidth, screenHeight, 0x66000000);
            guiGraphics.fill(x, y, x + WIDTH, y + height, BACKGROUND);
            guiGraphics.renderOutline(x, y, WIDTH, height, BORDER);
            guiGraphics.drawCenteredString(font, UiTexts.toComponent(title), screenWidth / 2, y + PADDING, 0xFFFFFF);
            int entryY = y + titleHeight;
            clampScroll();
            SettingsScrollbar bar = scrollbar(x, entryY, visibleCount);
            guiGraphics.enableScissor(x + 1, entryY, bar.contentRight(), y + height - 1);
            try {
                for (int i = 0; i < visibleCount; i++) {
                    int idx = i + scrollOffset;
                    if (idx >= values.size()) {
                        break;
                    }
                    T value = values.get(idx);
                    Component label = UiTexts.toComponent(labeler.apply(value));
                    boolean selectedValue = value != null && value.equals(selected);
                    int rowY = entryY + i * ENTRY_HEIGHT;
                    boolean hovered = mouseX >= x + 1 && mouseX < bar.contentRight() && mouseY >= rowY && mouseY < rowY + ENTRY_HEIGHT;
                    if (hovered) {
                        guiGraphics.fill(x + 1, rowY, x + WIDTH - 1, rowY + ENTRY_HEIGHT, HOVER_BG);
                    }
                    guiGraphics.drawString(font, label, x + PADDING + 4, rowY + (ENTRY_HEIGHT - font.lineHeight) / 2, selectedValue ? SELECTED_COLOR : NORMAL_COLOR, false);
                }
            } finally {
                guiGraphics.disableScissor();
            }
            bar.draw(guiGraphics);
        } finally {
            guiGraphics.pose().popPose();
        }
    }

    void mouseClicked(Font font, int screenWidth, int screenHeight, double mouseX, double mouseY) {
        int visibleCount = Math.min(MAX_VISIBLE, values.size());
        int titleHeight = font.lineHeight + PADDING * 2;
        int height = titleHeight + visibleCount * ENTRY_HEIGHT + PADDING;
        int x = (screenWidth - WIDTH) / 2;
        int y = (screenHeight - height) / 2;
        int entryY = y + titleHeight;
        clampScroll();
        SettingsScrollbar bar = scrollbar(x, entryY, visibleCount);
        if (scrollbarDrag.press(bar, mouseX, mouseY, offset -> scrollOffset = offset)) return;
        if (mouseX >= x + 1 && mouseX < bar.contentRight() && mouseY >= entryY && mouseY < entryY + visibleCount * ENTRY_HEIGHT) {
            int idx = (int) ((mouseY - entryY) / ENTRY_HEIGHT) + scrollOffset;
            if (idx >= 0 && idx < values.size()) {
                dismiss.run();
                onSelect.accept(values.get(idx));
            }
            return;
        }
        if (mouseX < x || mouseX >= x + WIDTH || mouseY < y || mouseY >= y + height) {
            dismiss.run();
        }
    }

    void mouseScrolled(double scrollY) {
        scrollOffset -= (int) Math.signum(scrollY);
        clampScroll();
    }

    private SettingsScrollbar scrollbar(int x, int entryY, int visibleCount) {
        return new SettingsScrollbar(x + WIDTH - 1, entryY, visibleCount * ENTRY_HEIGHT,
                new ScrollState(scrollOffset, values.size(), visibleCount));
    }

    private void clampScroll() {
        int maxScroll = Math.max(0, values.size() - MAX_VISIBLE);
        scrollOffset = Math.max(0, Math.min(scrollOffset, maxScroll));
    }
}
