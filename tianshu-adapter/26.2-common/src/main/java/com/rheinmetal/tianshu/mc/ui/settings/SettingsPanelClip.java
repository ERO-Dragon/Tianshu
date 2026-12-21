package com.rheinmetal.tianshu.mc.ui.settings;

import com.rheinmetal.tianshu.client.settings.layout.SettingsScreenLayout;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;

import java.util.List;

/** Outer panel and nested lists reserve the same scrollbar gap for both drawing and hit testing. */
record SettingsPanelClip(int left, int top, int right, int bottom) {
    static SettingsPanelClip panel(SettingsScreenLayout layout) {
        return new SettingsPanelClip(layout.rightX() + 1, layout.viewportTop(),
                layout.rightX() + layout.rightWidth() - 1, layout.viewportBottom());
    }

    SettingsPanelClip intersect(int x, int y, int width, int height) {
        int x0 = Math.max(x, left);
        int y0 = Math.max(y, top);
        int x1 = Math.min(x + width, contentRight());
        int y1 = Math.min(y + height, bottom);
        return x1 <= x0 || y1 <= y0 ? null : new SettingsPanelClip(x0, y0, x1, y1);
    }

    int contentRight() {
        return SettingsScrollbar.contentRightBeforeTrack(right);
    }

    boolean contains(double mouseX, double mouseY) {
        return mouseX >= left && mouseX < right && mouseY >= top && mouseY < bottom;
    }

    boolean containsContent(double mouseX, double mouseY) {
        return contains(mouseX, mouseY) && mouseX < contentRight();
    }

    void drawDecorations(GuiGraphicsExtractor graphics, List<SettingsDecoration> decorations, boolean background) {
        graphics.enableScissor(left, top, right, bottom);
        try {
            for (SettingsDecoration decoration : decorations) {
                if (background) decoration.drawBackground(graphics);
                else decoration.drawBorder(graphics);
            }
        } finally {
            graphics.disableScissor();
        }
    }

    void renderWidgets(GuiGraphicsExtractor graphics, Iterable<AbstractWidget> widgets, int mouseX, int mouseY,
                       float partialTick) {
        if (contentRight() <= left || bottom <= top) return;
        graphics.enableScissor(left, top, contentRight(), bottom);
        try {
            for (AbstractWidget widget : widgets) {
                widget.extractRenderState(graphics, mouseX, mouseY, partialTick);
            }
        } finally {
            graphics.disableScissor();
        }
    }
}
