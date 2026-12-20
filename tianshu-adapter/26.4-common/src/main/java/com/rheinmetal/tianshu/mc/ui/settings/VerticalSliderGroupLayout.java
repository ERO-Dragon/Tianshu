package com.rheinmetal.tianshu.mc.ui.settings;

import com.rheinmetal.tianshu.client.api.settings.layer.SettingsLayerElement;

import java.util.List;
import java.util.Objects;

/** Pixel geometry shared by the standalone vertical slider and its horizontal group. */
final class VerticalSliderGroupLayout {
    static final int COLUMN_WIDTH = 32;
    static final int COLUMN_GAP = 2;
    static final int SECTION_GAP = 10;

    private final List<SettingsLayerElement.VerticalSlider> sliders;
    private final int[] lefts;
    private final int contentWidth;

    VerticalSliderGroupLayout(List<SettingsLayerElement.VerticalSlider> sliders) {
        this.sliders = List.copyOf(sliders);
        this.lefts = new int[this.sliders.size()];
        long right = 0L;
        for (int i = 0; i < this.sliders.size(); i++) {
            if (i > 0) {
                int gap = startsNewSection(i) ? SECTION_GAP : COLUMN_GAP;
                right += gap;
            }
            lefts[i] = (int) Math.min(Integer.MAX_VALUE, right);
            right += COLUMN_WIDTH;
        }
        contentWidth = (int) Math.min(Integer.MAX_VALUE, right);
    }

    int contentWidth() {
        return contentWidth;
    }

    int sliderCount() {
        return sliders.size();
    }

    int sliderLeft(int index) {
        return lefts[index];
    }

    SettingsLayerElement.VerticalSlider slider(int index) {
        return sliders.get(index);
    }

    int firstVisible(int scrollOffset) {
        int low = 0;
        int high = lefts.length;
        while (low < high) {
            int middle = (low + high) >>> 1;
            if ((long) lefts[middle] + COLUMN_WIDTH <= scrollOffset) {
                low = middle + 1;
            } else {
                high = middle;
            }
        }
        return low;
    }

    int endVisible(int scrollOffset, int viewportWidth) {
        long right = (long) scrollOffset + Math.max(0, viewportWidth);
        int low = 0;
        int high = lefts.length;
        while (low < high) {
            int middle = (low + high) >>> 1;
            if (lefts[middle] < right) {
                low = middle + 1;
            } else {
                high = middle;
            }
        }
        return low;
    }

    int sliderAt(int contentX) {
        int low = 0;
        int high = lefts.length - 1;
        while (low <= high) {
            int middle = (low + high) >>> 1;
            int left = lefts[middle];
            if (contentX < left) {
                high = middle - 1;
            } else if ((long) contentX >= (long) left + COLUMN_WIDTH) {
                low = middle + 1;
            } else {
                return middle;
            }
        }
        return -1;
    }

    int clampScrollOffset(int offset, int viewportWidth) {
        return Math.max(0, Math.min(offset, Math.max(0, contentWidth - Math.max(0, viewportWidth))));
    }

    int preferredWidth() {
        return contentWidth;
    }

    private boolean startsNewSection(int index) {
        SettingsLayerElement.VerticalSlider previous = sliders.get(index - 1);
        SettingsLayerElement.VerticalSlider current = sliders.get(index);
        return !current.section().isBlank() && !Objects.equals(previous.section(), current.section());
    }
}
