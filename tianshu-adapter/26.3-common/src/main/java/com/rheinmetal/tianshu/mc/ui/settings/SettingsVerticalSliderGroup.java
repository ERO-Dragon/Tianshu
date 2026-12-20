package com.rheinmetal.tianshu.mc.ui.settings;

import com.mojang.blaze3d.platform.InputConstants;
import com.rheinmetal.tianshu.client.api.settings.layer.SettingsLayerElement;
import com.rheinmetal.tianshu.client.api.text.UiText;
import com.rheinmetal.tianshu.mc.ui.UiMouse;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** A single interactive surface for one vertical slider or a horizontally arranged slider group. */
final class SettingsVerticalSliderGroup extends AbstractWidget {
    private static final int TRACK_WIDTH = 6;
    private static final int LABEL_HEIGHT = 22;
    private static final int SECTION_HEIGHT = 16;
    private static final int SCROLLBAR_HEIGHT = 4;
    private static final int TRACK_BACKGROUND = 0xFF454C52;
    private static final int TRACK_RECOMMENDED = 0x443D90B8;
    private static final int TRACK_NORMAL = 0xFF58A9D0;
    private static final int TRACK_WARNING = 0xFFFFC14A;
    private static final int TRACK_MARKER = 0xFFE3E8EB;
    private static final int TRACK_THUMB_BORDER = 0xFF101518;
    private static final int LABEL_COLOR = 0xFFB9C2C8;
    private static final int SECTION_COLOR = 0xFFE0E6E9;
    private static final int SCROLL_TRACK = 0xFF32393E;
    private static final int SCROLL_THUMB = 0xFF9AA9B1;

    private final Font font;
    private final VerticalSliderGroupLayout layout;
    private final List<Component> labels;
    private final List<List<net.minecraft.util.FormattedCharSequence>> wrappedLabels;
    private final List<Component> sections;
    private final boolean hasSections;
    private int scrollOffset;
    private int selectedIndex = -1;
    private int draggingSlider = -1;
    private boolean draggingScrollbar;
    private int scrollbarGrabOffset;

    SettingsVerticalSliderGroup(int x, int y, int width, int height,
                                List<SettingsLayerElement.VerticalSlider> sliders, Font font) {
        super(x, y, Math.max(1, width), Math.max(1, height), Component.empty());
        this.font = font;
        this.layout = new VerticalSliderGroupLayout(sliders);
        this.labels = new ArrayList<>(sliders.size());
        this.wrappedLabels = new ArrayList<>(sliders.size());
        this.sections = new ArrayList<>(sliders.size());
        boolean containsSections = false;
        for (SettingsLayerElement.VerticalSlider slider : sliders) {
            Component label = UiTexts.toComponent(slider.label());
            labels.add(label);
            wrappedLabels.add(font.split(label, VerticalSliderGroupLayout.COLUMN_WIDTH - 2));
            sections.add(UiTexts.toComponent(slider.section()));
            containsSections |= !slider.section().isBlank();
        }
        hasSections = containsSections;
        this.active = !sliders.isEmpty();
    }

    static int preferredWidth(SettingsLayerElement.VerticalSliderGroup group) {
        return new VerticalSliderGroupLayout(group.sliders()).preferredWidth();
    }

    void syncPosition(int x, int y, int width, int height) {
        setX(x);
        setY(y);
        setWidth(Math.max(1, width));
        setHeight(Math.max(1, height));
        setScrollOffset(scrollOffset);
    }

    boolean scrollHorizontally(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (!active || !visible || !isMouseOver(mouseX, mouseY) || maxScroll() == 0) {
            return false;
        }
        double amount = scrollX == 0.0 ? scrollY : scrollX;
        if (amount == 0.0) {
            return false;
        }
        int previousOffset = scrollOffset;
        setScrollOffset(scrollOffset - (int) Math.round(amount * VerticalSliderGroupLayout.COLUMN_WIDTH));
        return scrollOffset != previousOffset;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        return scrollHorizontally(mouseX, mouseY, scrollX, scrollY) ||
                super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (!UiMouse.isLeft(event.button())) {
            return false;
        }
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public void onClick(MouseButtonEvent event, boolean doubleClick) {
        double mouseX = event.x();
        double mouseY = event.y();
        if (overScrollbar(mouseY) && maxScroll() > 0) {
            beginScrollbarDrag(mouseX);
            return;
        }
        int index = indexAt(mouseX);
        if (index < 0 || !overTrack(mouseY)) {
            return;
        }
        selectedIndex = index;
        draggingSlider = index;
        setSliderAt(index, mouseY);
    }

    @Override
    protected void onDrag(MouseButtonEvent event, double dragX, double dragY) {
        double mouseX = event.x();
        double mouseY = event.y();
        if (draggingScrollbar) {
            dragScrollbar(mouseX);
        } else if (draggingSlider >= 0) {
            setSliderAt(draggingSlider, mouseY);
        }
    }

    @Override
    public void onRelease(MouseButtonEvent event) {
        draggingSlider = -1;
        draggingScrollbar = false;
    }

    @Override
    public void mouseMoved(double mouseX, double mouseY) {
        if (draggingSlider < 0 && !draggingScrollbar && isMouseOver(mouseX, mouseY) && overTrack(mouseY)) {
            int hovered = indexAt(mouseX);
            if (hovered >= 0) {
                selectedIndex = hovered;
            }
        }
        super.mouseMoved(mouseX, mouseY);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (layout.sliderCount() == 0) {
            return false;
        }
        int keyCode = event.key();
        if (keyCode == InputConstants.KEY_LEFT || keyCode == InputConstants.KEY_RIGHT) {
            int direction = keyCode == InputConstants.KEY_RIGHT ? 1 : -1;
            int current = selectedIndex < 0 ? firstVisibleIndex() : selectedIndex;
            if (current < 0) {
                int next = layout.firstVisible(scrollOffset);
                selectedIndex = clampIndex(direction > 0 ? next : next - 1);
            } else {
                selectedIndex = clampIndex(current + direction);
            }
            revealSelectedSlider();
            return true;
        }
        if (keyCode == InputConstants.KEY_UP || keyCode == InputConstants.KEY_DOWN) {
            int current = selectedIndex < 0 ? firstVisibleIndex() : selectedIndex;
            if (current < 0) {
                return false;
            }
            SettingsLayerElement.VerticalSlider slider = layout.slider(current);
            double direction = keyCode == InputConstants.KEY_UP ? 1.0 : -1.0;
            double increment = (slider.max() - slider.min()) / 100.0;
            if ((event.modifiers() & InputConstants.MOD_SHIFT) != 0) {
                increment *= 10.0;
            }
            slider.setter().accept(clamp(slider.currentValue() + direction * increment,
                    slider.min(), slider.max()));
            selectedIndex = current;
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public void extractWidgetRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        if (layout.sliderCount() == 0) {
            return;
        }
        int left = getX();
        int top = getY();
        int right = left + getWidth();
        int bottom = top + getHeight();
        int labelsTop = Math.max(top, bottom - LABEL_HEIGHT - SCROLLBAR_HEIGHT - 2);
        int trackTop = trackTop();
        int trackBottom = Math.max(trackTop, trackBottom());

        graphics.enableScissor(left, top, right, bottom);
        try {
            renderSections(graphics, trackTop - SECTION_HEIGHT - 1);
            int start = layout.firstVisible(scrollOffset);
            int end = layout.endVisible(scrollOffset, getWidth());
            for (int index = start; index < end; index++) {
                renderSlider(graphics, index, trackTop, trackBottom, labelsTop);
            }
            renderHorizontalScrollbar(graphics, bottom);
        } finally {
            graphics.disableScissor();
        }
        updateTooltip(mouseX, mouseY, trackTop, trackBottom);
    }

    @Override
    protected void updateWidgetNarration(NarrationElementOutput output) {
        if (layout.sliderCount() == 0) {
            defaultButtonNarrationText(output);
            return;
        }
        int index = selectedIndex < 0 ? 0 : clampIndex(selectedIndex);
        Component value = Component.literal(String.format(Locale.ROOT, "%.1f", layout.slider(index).currentValue()));
        output.add(net.minecraft.client.gui.narration.NarratedElementType.TITLE,
                Component.translatable("tianshu.gui.settings.option.selected", labels.get(index), value));
    }

    private void renderSlider(GuiGraphicsExtractor graphics, int index, int trackTop, int trackBottom, int labelsTop) {
        SettingsLayerElement.VerticalSlider slider = layout.slider(index);
        int columnLeft = getX() + layout.sliderLeft(index) - scrollOffset;
        int columnRight = columnLeft + VerticalSliderGroupLayout.COLUMN_WIDTH;
        boolean hovered = index == selectedIndex;
        if (hovered) {
            graphics.fill(columnLeft, getY(), columnRight, getY() + getHeight(), 0x142F91B5);
        }

        int railLeft = columnLeft + (VerticalSliderGroupLayout.COLUMN_WIDTH - TRACK_WIDTH) / 2;
        int railRight = railLeft + TRACK_WIDTH;
        graphics.fill(railLeft, trackTop, railRight, trackBottom + 1, TRACK_BACKGROUND);

        if (slider.hasSafeRange()) {
            int safeTop = valueY(slider, slider.safeMax(), trackTop, trackBottom);
            int safeBottom = valueY(slider, slider.safeMin(), trackTop, trackBottom);
            graphics.fill(railLeft - 2, Math.min(safeTop, safeBottom), railRight + 2,
                    Math.max(safeTop + 1, safeBottom), TRACK_RECOMMENDED);
            graphics.fill(railLeft - 2, safeTop, railRight + 2, safeTop + 1, TRACK_MARKER);
            graphics.fill(railLeft - 2, safeBottom, railRight + 2, safeBottom + 1, TRACK_MARKER);
        }

        int valueY = valueY(slider, slider.currentValue(), trackTop, trackBottom);
        int originY = valueY(slider, slider.min() < 0.0 && slider.max() > 0.0 ? 0.0 : slider.min(),
                trackTop, trackBottom);
        boolean outsideSafeRange = slider.currentValue() < slider.safeMin()
                || slider.currentValue() > slider.safeMax();
        graphics.fill(railLeft, Math.min(valueY, originY), railRight,
                Math.max(valueY + 1, originY), outsideSafeRange ? TRACK_WARNING : TRACK_NORMAL);
        if (slider.min() < 0.0 && slider.max() > 0.0) {
            graphics.fill(railLeft - 4, originY, railRight + 4, originY + 1, TRACK_MARKER);
        }

        int thumbTop = valueY - 4;
        graphics.fill(columnLeft + 8, thumbTop - 1, columnRight - 8, thumbTop + 8, TRACK_THUMB_BORDER);
        graphics.fill(columnLeft + 9, thumbTop, columnRight - 9, thumbTop + 7,
                outsideSafeRange ? TRACK_WARNING : 0xFFF1F4F5);

        List<net.minecraft.util.FormattedCharSequence> lines = wrappedLabels.get(index);
        int lineY = labelsTop + Math.max(0, (LABEL_HEIGHT - Math.min(2, lines.size()) * font.lineHeight) / 2);
        int lineCount = Math.min(2, lines.size());
        for (int line = 0; line < lineCount; line++) {
            graphics.centeredText(font, lines.get(line), columnLeft + VerticalSliderGroupLayout.COLUMN_WIDTH / 2,
                    lineY + line * font.lineHeight, hovered ? 0xFFFFFFFF : LABEL_COLOR);
        }
    }

    private void renderSections(GuiGraphicsExtractor graphics, int y) {
        int start = layout.firstVisible(scrollOffset);
        int end = layout.endVisible(scrollOffset, getWidth());
        for (int index = start; index < end; index++) {
            Component section = sections.get(index);
            if (section.getString().isBlank() || (index > start && sections.get(index - 1).equals(section))) {
                continue;
            }
            int sectionEnd = index + 1;
            while (sectionEnd < layout.sliderCount() && sections.get(sectionEnd).equals(section)) {
                sectionEnd++;
            }
            int sectionLeft = getX() + layout.sliderLeft(index) - scrollOffset;
            int sectionRight = sectionEnd < layout.sliderCount()
                    ? getX() + layout.sliderLeft(sectionEnd) - scrollOffset - VerticalSliderGroupLayout.COLUMN_GAP
                    : getX() + layout.contentWidth() - scrollOffset;
            int clippedLeft = Math.max(getX(), sectionLeft);
            int clippedRight = Math.min(getX() + getWidth(), sectionRight);
            if (clippedRight <= clippedLeft) {
                continue;
            }
            List<net.minecraft.util.FormattedCharSequence> lines = font.split(section,
                    Math.max(1, clippedRight - clippedLeft));
            if (!lines.isEmpty()) {
                graphics.centeredText(font, lines.get(0), (clippedLeft + clippedRight) / 2,
                        y, SECTION_COLOR);
            }
        }
    }

    private void renderHorizontalScrollbar(GuiGraphicsExtractor graphics, int bottom) {
        int maxScroll = maxScroll();
        if (maxScroll <= 0) {
            return;
        }
        int trackLeft = getX();
        int trackRight = getX() + getWidth();
        int trackTop = bottom - SCROLLBAR_HEIGHT;
        int thumbWidth = scrollbarThumbWidth();
        int thumbTravel = Math.max(0, getWidth() - thumbWidth);
        int thumbLeft = trackLeft + (int) Math.round((double) thumbTravel * scrollOffset / maxScroll);
        graphics.fill(trackLeft, trackTop + 1, trackRight, bottom - 1, SCROLL_TRACK);
        graphics.fill(thumbLeft, trackTop, thumbLeft + thumbWidth, bottom, SCROLL_THUMB);
    }

    private void updateTooltip(int mouseX, int mouseY, int trackTop, int trackBottom) {
        if (draggingSlider >= 0) {
            setTooltip(tooltipFor(draggingSlider));
            return;
        }
        if (isMouseOver(mouseX, mouseY) && mouseY >= trackTop && mouseY <= trackBottom) {
            int hovered = indexAt(mouseX);
            if (hovered >= 0) {
                selectedIndex = hovered;
                setTooltip(tooltipFor(hovered));
                return;
            }
        }
        setTooltip(null);
    }

    private Tooltip tooltipFor(int index) {
        SettingsLayerElement.VerticalSlider slider = layout.slider(index);
        Component value = Component.literal(String.format(Locale.ROOT, "%.1f", slider.currentValue()));
        Component message = Component.translatable("tianshu.gui.settings.option.selected", labels.get(index), value);
        boolean outsideSafeRange = slider.currentValue() < slider.safeMin()
                || slider.currentValue() > slider.safeMax();
        if (outsideSafeRange && !slider.warning().isBlank()) {
            message = message.copy().append("\n").append(UiTexts.toComponent(slider.warning()));
        }
        return Tooltip.create(message);
    }

    private void setSliderAt(int index, double mouseY) {
        SettingsLayerElement.VerticalSlider slider = layout.slider(index);
        int trackTop = trackTop();
        int trackBottom = trackBottom();
        if (trackBottom <= trackTop) {
            return;
        }
        double fraction = clamp((trackBottom - mouseY) / (trackBottom - trackTop), 0.0, 1.0);
        slider.setter().accept(slider.min() + (slider.max() - slider.min()) * fraction);
    }

    private int indexAt(double mouseX) {
        int contentX = (int) Math.floor(mouseX - getX() + scrollOffset);
        return layout.sliderAt(contentX);
    }

    private int trackTop() {
        int sectionInset = hasSections ? SECTION_HEIGHT + 2 : 2;
        return Math.min(getY() + getHeight() - 1, getY() + sectionInset);
    }

    private int trackBottom() {
        int availableBottom = getY() + getHeight() - LABEL_HEIGHT - SCROLLBAR_HEIGHT - 5;
        return Math.max(trackTop(), Math.min(getY() + getHeight() - 1, availableBottom));
    }

    private int valueY(SettingsLayerElement.VerticalSlider slider, double value, int trackTop, int trackBottom) {
        double fraction = (clamp(value, slider.min(), slider.max()) - slider.min()) / (slider.max() - slider.min());
        return trackBottom - (int) Math.round((trackBottom - trackTop) * fraction);
    }

    private boolean overTrack(double mouseY) {
        return mouseY >= trackTop() && mouseY <= trackBottom();
    }

    private boolean overScrollbar(double mouseY) {
        return mouseY >= getY() + getHeight() - SCROLLBAR_HEIGHT;
    }

    private void beginScrollbarDrag(double mouseX) {
        int thumbWidth = scrollbarThumbWidth();
        int thumbLeft = scrollbarThumbLeft(thumbWidth);
        if (mouseX >= thumbLeft && mouseX <= thumbLeft + thumbWidth) {
            scrollbarGrabOffset = (int) Math.round(mouseX - thumbLeft);
        } else {
            scrollbarGrabOffset = thumbWidth / 2;
            updateScrollFromThumb(mouseX - scrollbarGrabOffset, thumbWidth);
        }
        draggingScrollbar = true;
        draggingSlider = -1;
    }

    private void dragScrollbar(double mouseX) {
        updateScrollFromThumb(mouseX - scrollbarGrabOffset, scrollbarThumbWidth());
    }

    private void updateScrollFromThumb(double thumbLeft, int thumbWidth) {
        int travel = Math.max(0, getWidth() - thumbWidth);
        if (travel == 0) {
            setScrollOffset(0);
            return;
        }
        double fraction = clamp((thumbLeft - getX()) / travel, 0.0, 1.0);
        setScrollOffset((int) Math.round(maxScroll() * fraction));
    }

    private int scrollbarThumbLeft(int thumbWidth) {
        int travel = Math.max(0, getWidth() - thumbWidth);
        return getX() + (maxScroll() == 0 ? 0 : (int) Math.round((double) travel * scrollOffset / maxScroll()));
    }

    private int scrollbarThumbWidth() {
        if (layout.contentWidth() <= 0) {
            return getWidth();
        }
        return Math.min(getWidth(), Math.max(18,
                (int) Math.round((double) getWidth() * getWidth() / layout.contentWidth())));
    }

    private int maxScroll() {
        return Math.max(0, layout.contentWidth() - getWidth());
    }

    private void setScrollOffset(int offset) {
        scrollOffset = layout.clampScrollOffset(offset, getWidth());
        if (selectedIndex >= 0 && !isVisible(selectedIndex)) {
            int first = layout.firstVisible(scrollOffset);
            selectedIndex = first < layout.endVisible(scrollOffset, getWidth()) ? first : -1;
        }
    }

    private int firstVisibleIndex() {
        int first = layout.firstVisible(scrollOffset);
        return first < layout.endVisible(scrollOffset, getWidth()) ? first : -1;
    }

    private void revealSelectedSlider() {
        int left = layout.sliderLeft(selectedIndex);
        int right = left + VerticalSliderGroupLayout.COLUMN_WIDTH;
        int offset = scrollOffset;
        if (left < offset) {
            offset = left;
        } else if (right > offset + getWidth()) {
            offset = getWidth() < VerticalSliderGroupLayout.COLUMN_WIDTH ? left : right - getWidth();
        }
        setScrollOffset(offset);
    }

    private boolean isVisible(int index) {
        int left = layout.sliderLeft(index);
        int right = left + VerticalSliderGroupLayout.COLUMN_WIDTH;
        return left < scrollOffset + getWidth() && right > scrollOffset;
    }

    private int clampIndex(int index) {
        return Math.max(0, Math.min(index, layout.sliderCount() - 1));
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }
}
