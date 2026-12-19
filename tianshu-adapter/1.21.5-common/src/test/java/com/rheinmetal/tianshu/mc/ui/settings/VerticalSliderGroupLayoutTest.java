package com.rheinmetal.tianshu.mc.ui.settings;

import com.rheinmetal.tianshu.client.api.settings.layer.SettingsLayerElement;
import com.rheinmetal.tianshu.client.api.text.UiText;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class VerticalSliderGroupLayoutTest {
    @Test
    void keepsEveryColumnWideEnoughAndSeparatesSections() {
        SettingsLayerElement.VerticalSlider first = slider("first", "identity");
        SettingsLayerElement.VerticalSlider second = slider("second", "identity");
        SettingsLayerElement.VerticalSlider third = slider("third", "expression");
        VerticalSliderGroupLayout layout = new VerticalSliderGroupLayout(List.of(first, second, third));

        assertEquals(0, layout.sliderLeft(0));
        assertEquals(34, layout.sliderLeft(1));
        assertEquals(76, layout.sliderLeft(2));
        assertEquals(108, layout.contentWidth());
        assertEquals(0, layout.sliderAt(31));
        assertEquals(1, layout.sliderAt(34));
        assertEquals(2, layout.sliderAt(76));
        assertEquals(-1, layout.sliderAt(33));
    }

    @Test
    void fitsTwentyThreeControlsInAnEightHundredPixelViewport() {
        List<SettingsLayerElement.VerticalSlider> sliders = java.util.stream.IntStream.range(0, 23)
                .mapToObj(index -> slider("axis." + index, index < 8 ? "identity" : "expression"))
                .toList();
        VerticalSliderGroupLayout layout = new VerticalSliderGroupLayout(sliders);
        int viewportWidth = 800;

        assertEquals(788, layout.contentWidth());
        assertEquals(23, layout.endVisible(0, viewportWidth));
        assertEquals(0, layout.clampScrollOffset(1, viewportWidth));
    }

    @Test
    void clampsViewportAndFindsVisibleColumnsWithoutScanningAllItems() {
        List<SettingsLayerElement.VerticalSlider> sliders = java.util.stream.IntStream.range(0, 23)
                .mapToObj(index -> slider("axis." + index, "expression"))
                .toList();
        VerticalSliderGroupLayout layout = new VerticalSliderGroupLayout(sliders);

        assertEquals(0, layout.clampScrollOffset(-10, 200));
        assertEquals(layout.contentWidth() - 200, layout.clampScrollOffset(Integer.MAX_VALUE, 200));
        int offset = 5 * (VerticalSliderGroupLayout.COLUMN_WIDTH + VerticalSliderGroupLayout.COLUMN_GAP);
        assertEquals(5, layout.firstVisible(offset));
        assertEquals(8, layout.endVisible(offset, 100));
    }

    private static SettingsLayerElement.VerticalSlider slider(String id, String section) {
        return new SettingsLayerElement.VerticalSlider(id, UiText.literal(section), UiText.literal(id),
                () -> 0.0, 0.0, 1.0, ignored -> { }, 0.0, 1.0, UiText.literal(""));
    }
}
