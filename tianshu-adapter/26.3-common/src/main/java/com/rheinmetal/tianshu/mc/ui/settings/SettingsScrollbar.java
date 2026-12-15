package com.rheinmetal.tianshu.mc.ui.settings;

import com.rheinmetal.tianshu.mc.ui.UiMouse;

import com.rheinmetal.tianshu.client.settings.layout.ScrollState;
import com.rheinmetal.tianshu.client.settings.layout.SettingsLayoutMetrics;
import net.minecraft.client.gui.GuiGraphicsExtractor;

import java.util.function.IntConsumer;

/** Drawing and pointer input share one track in GUI coordinates. Scroll units can be rows or pixels. */
record SettingsScrollbar(int right, int top, int height, ScrollState scroll) {
    static final int WIDTH = 6;
    private static final int MIN_THUMB = 16;

    static int contentRightBeforeTrack(int trackRight) {
        return trackRight - WIDTH - SettingsLayoutMetrics.GAP;
    }

    int contentRight() {
        return visible() ? contentRightBeforeTrack(right) : right;
    }

    boolean visible() {
        return height > 1 && scroll.viewportHeight() > 0 && scroll.canScroll();
    }

    private int thumbHeight() {
        long proportional = (long) height * scroll.viewportHeight() / scroll.contentHeight();
        return (int) Math.min(height - 1, Math.max(MIN_THUMB, proportional));
    }

    private int travel() {
        return height - thumbHeight();
    }

    private double position() {
        return (double) travel() * scroll.offset() / scroll.maxOffset();
    }

    void draw(GuiGraphicsExtractor graphics) {
        if (!visible()) return;
        int thumbTop = top + (int) Math.round(position());
        graphics.fill(right - WIDTH, top, right, top + height, 0x66000000);
        graphics.fill(right - WIDTH, thumbTop, right, thumbTop + thumbHeight(), 0xFFB0B0B0);
    }

    /** Owned by the screen so a page rebuild or leaving the track doesn't interrupt a drag. */
    static final class Drag {
        private SettingsScrollbar track;
        private IntConsumer move;
        private double grab;
        private int lastOffset;

        boolean press(SettingsScrollbar bar, double x, double y, IntConsumer onMove) {
            if (!bar.visible() || x < bar.right - WIDTH || x >= bar.right || y < bar.top || y >= bar.top + bar.height) {
                return false;
            }
            track = bar;
            move = onMove;
            lastOffset = bar.scroll.offset();
            double local = y - bar.top;
            long thumb = Math.round(bar.position());
            if (local >= thumb && local < thumb + bar.thumbHeight()) {
                grab = local - bar.position();
            } else {
                grab = bar.thumbHeight() / 2.0;
                // A press is always the left button, so the thumb jumps to it the same way a drag would.
                drag(y, com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT);
            }
            return true;
        }

        boolean drag(double y, int button) {
            if (!UiMouse.isLeft(button) || track == null) return false;
            double fraction = Math.clamp((y - track.top - grab) / track.travel(), 0.0, 1.0);
            int offset = (int) Math.round(fraction * track.scroll.maxOffset());
            if (offset != lastOffset) {
                lastOffset = offset;
                move.accept(offset);
            }
            return true;
        }

        boolean release(int button) {
            if (!UiMouse.isLeft(button) || track == null) return false;
            track = null;
            move = null;
            return true;
        }
    }
}
