package com.rheinmetal.tianshu.mc.ui.settings;

import com.rheinmetal.tianshu.client.api.settings.layer.SettingsLayerElement;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;

import java.util.function.Consumer;

final class SettingsSlider extends AbstractSliderButton {
    private final Component label;
    private final double min;
    private final double max;
    private final Consumer<Double> onChange;
    private final boolean showLabel;
    private double actualValue;
    private SettingsLayerElement.Slider range;
    private Tooltip warning;

    SettingsSlider(int x, int y, int width, int height, SettingsLayerElement.Slider slider) {
        this(x, y, width, height, UiTexts.toComponent(slider.label()), slider.currentValue(),
                slider.min(), slider.max(), slider.setter()::accept);
        if (slider.hasSafeRange()) {
            range = slider;
            if (!slider.warning().isBlank()) {
                warning = Tooltip.create(UiTexts.toComponent(slider.warning()));
            }
            updateMessage();
        }
    }

    /** A preset can move several sliders together. Only user input invokes the setter. */
    void syncValue(double current) {
        if (actualValue != current) {
            actualValue = current;
            value = normalize(current, min, max);
            updateMessage();
        }
    }

    SettingsSlider(int x, int y, int width, int height, Component label, double value, double min, double max, Consumer<Double> onChange) {
        this(x, y, width, height, label, value, min, max, onChange, true);
    }

    SettingsSlider(int x, int y, int width, int height, Component label, double value, double min, double max, Consumer<Double> onChange, boolean showLabel) {
        super(x, y, width, height, Component.empty(), normalize(value, min, max));
        this.label = label == null ? Component.empty() : label;
        this.min = min;
        this.max = max;
        this.onChange = onChange;
        this.showLabel = showLabel;
        this.actualValue = clamp(value, min, max);
        updateMessage();
    }

    @Override
    protected void updateMessage() {
        if (range != null) {
            setTooltip(outsideRange() ? warning : null);
        }
        String valueLabel = String.format("%.2f", actualValue);
        setMessage(showLabel && !label.getString().isBlank()
                ? Component.translatable("tianshu.gui.settings.option.selected", label, valueLabel)
                : Component.literal(valueLabel));
    }

    @Override
    protected void applyValue() {
        actualValue = min + (max - min) * value;
        if (onChange != null) {
            onChange.accept(actualValue);
        }
    }

    @Override
    public void extractWidgetRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        super.extractWidgetRenderState(graphics, mouseX, mouseY, partialTick);
        if (range == null) {
            return;
        }
        // Match the travel of the eight-pixel vanilla thumb, measured at its centre.
        int left = getX() + 4;
        int width = getWidth() - 8;
        int y = getY() + getHeight() - 3;
        int start = left + (int) Math.round(width * normalize(range.safeMin(), min, max));
        int end = left + (int) Math.round(width * normalize(range.safeMax(), min, max));
        graphics.fill(left, y, left + width, y + 2, outsideRange() ? 0xFFFFC14A : 0xFF60686F);
        graphics.fill(start, y - 2, start + 1, y + 2, 0xFFFFFFFF);
        graphics.fill(end, y - 2, end + 1, y + 2, 0xFFFFFFFF);
    }

    private boolean outsideRange() {
        return actualValue < range.safeMin() || actualValue > range.safeMax();
    }

    private static double normalize(double value, double min, double max) {
        if (max <= min) {
            return 0.0;
        }
        return (clamp(value, min, max) - min) / (max - min);
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }
}
