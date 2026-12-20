package com.rheinmetal.tianshu.mc.ui.settings;

import com.rheinmetal.tianshu.client.api.settings.layer.SettingsLayerElement;
import com.rheinmetal.tianshu.client.api.settings.layer.SettingsLayerModel;
import com.rheinmetal.tianshu.mc.ui.UiMouse;
import com.rheinmetal.tianshu.client.api.text.UiText;
import com.rheinmetal.tianshu.client.settings.layout.SettingsLayoutMetrics;
import com.rheinmetal.tianshu.client.settings.layout.ScrollState;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Checkbox;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Renderable;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Draws one {@link SettingsLayerModel} as a centred panel.
 *
 * <p>It uses the same controls and metrics as the settings page — {@link SettingsTextWidget} for labels,
 * {@link SettingsListItemWidget} for rows, {@link SettingsLayoutMetrics} for spacing, the same button
 * styling and the same selected-row marker — so a layer looks like part of the page instead of a second
 * design. What it adds is only what a layer needs: a centred frame, one scrollable list window and
 * per-frame reads of the description.
 *
 * <p>Drawing order inside the frame is fixed: frame background, then text content (title, rows, empty
 * hint, status), then the input and button widgets the screen owns. The page underneath is deliberately
 * not drawn here: it is already on screen as a lower layer of the GUI stack, and painting it again would
 * put its text above this panel.
 *
 * <p>A layer has at most one vertically scrollable region: a list, a checkbox group or a form. A
 * {@link SettingsVerticalSliderGroup} may add its own horizontal viewport inside that region.
 */
final class VanillaSettingsLayerRenderer {
    private static final int PANEL_MARGIN = 16;
    private static final int MAX_PANEL_WIDTH = 320;
    private static final int DEFAULT_VERTICAL_CONTROL_HEIGHT = 196;
    private static final int VISIBLE_ROWS = 8;
    private static final int TEXT_MAX_LENGTH = 96;
    private static final int ROW_HEIGHT = SettingsLayoutMetrics.CONTROL_HEIGHT;
    private static final int ACTION_WIDTH = 96;
    private static final int FRAME_COLOR = 0xFF141A1E;
    private static final int FRAME_BORDER_COLOR = 0xFF8A9AA5;
    private static final int TITLE_COLOR = 0xFFFFFFFF;
    private static final int LABEL_COLOR = 0xFFA0A0A0;
    private static final int ROW_COLOR = 0xFFD0D0D0;
    private static final int ROW_SELECTED_COLOR = 0xFFFFD479;
    private static final int STATUS_COLOR = 0xFFB9D5DE;
    private static final int EMPTY_COLOR = 0xFF9A9A9A;
    final SettingsScrollbar.Drag scrollbarDrag = new SettingsScrollbar.Drag();

    private final Consumer<AbstractWidget> widgetSink;
    private final Runnable closeRequest;
    private final Consumer<SettingsLayerElement.Select> openPicker;
    private final List<Runnable> bindings = new ArrayList<>();
    private SettingsLayerElement.Form form;
    private List<SettingsLayerElement> formContents = List.of();
    private int formHeight;
    private int verticalControlHeight = DEFAULT_VERTICAL_CONTROL_HEIGHT;
    private final List<FormWidget> formWidgets = new ArrayList<>();
    private final Set<AbstractWidget> formWidgetSet = Collections.newSetFromMap(new IdentityHashMap<>());
    private final List<SettingsVerticalSliderGroup> verticalSliderGroups = new ArrayList<>();

    private record FormWidget(AbstractWidget widget, int originalY) { }
    private int panelX;
    private int panelY;
    private int panelWidth;
    private int panelHeight;
    private int contentX;
    private int contentWidth;
    private int listTop;
    private int listHeight;
    private int visibleRows = VISIBLE_ROWS;
    private int listOffset;
    private final List<Checkbox> checkboxes = new ArrayList<>();
    private SettingsLayerElement.List list;
    private EditBox initialFocus;
    private List<String> rowIds = List.of();
    private List<SettingsListItemWidget> rows = List.of();
    /** The selection the current rows were built for: row colour is baked into the component, not read per frame. */
    private String rowSelection = "";
    /** Memo of the last visible-items computation: {@code refresh} runs on every frame of the layer. */
    private SettingsLayerElement.List cachedFor;
    private List<String> cachedSource;
    private String cachedTerm;
    private List<String> cachedVisible = List.of();

    VanillaSettingsLayerRenderer(Consumer<AbstractWidget> widgetSink, Runnable closeRequest,
                                 Consumer<SettingsLayerElement.Select> openPicker) {
        this.openPicker = openPicker;
        this.widgetSink = widgetSink == null ? widget -> { } : widgetSink;
        this.closeRequest = closeRequest == null ? () -> { } : closeRequest;
    }

    /**
     * Creates the panel and its controls. Called once per window, from the screen's own init.
     *
     * <p>The frame is measured before it is placed so it can be centred; the measuring and the placing
     * walks share {@link #heightOf}, so they cannot disagree about how tall the panel is.
     */
    void build(SettingsLayerModel layer, Font font, int screenWidth, int screenHeight) {
        int availableWidth = Math.max(1, screenWidth - 2 * PANEL_MARGIN);
        panelWidth = Math.min(availableWidth, preferredPanelWidth(layer));
        contentWidth = Math.max(1, panelWidth - 2 * SettingsLayoutMetrics.SECTION_PADDING);
        verticalSliderGroups.clear();
        // A list or checkbox group scrolls in rows, a variable-height form scrolls in pixels.
        boolean hasRows = false;
        for (SettingsLayerElement element : layer.elements()) {
            if (element instanceof SettingsLayerElement.Form described) {
                form = described;
                formContents = form.elements();
            } else if (element instanceof SettingsLayerElement.List) {
                hasRows = true;
            } else if (element instanceof SettingsLayerElement.Checks checks) {
                visibleRows = Math.min(VISIBLE_ROWS, checks.options().size());
                hasRows = visibleRows > 0;
            }
        }
        int fixedHeight = fixedLayerHeight(layer, font, contentWidth);
        int availableControlHeight = Math.max(1, screenHeight - 2 * PANEL_MARGIN - fixedHeight);
        int topLevelVerticalControls = verticalControlCount(layer.elements());
        boolean formHasVerticalControls = verticalControlCount(formContents) > 0;
        int verticalControlSlots = topLevelVerticalControls + (formHasVerticalControls ? 1 : 0);
        verticalControlHeight = verticalControlSlots == 0
                ? DEFAULT_VERTICAL_CONTROL_HEIGHT
                : Math.min(DEFAULT_VERTICAL_CONTROL_HEIGHT,
                        Math.max(1, availableControlHeight / verticalControlSlots));
        int availableFormHeight = Math.max(1,
                availableControlHeight - topLevelVerticalControls * verticalControlHeight);
        int height = SettingsLayoutMetrics.SECTION_PADDING * 2
                + font.lineHeight + SettingsLayoutMetrics.SECTION_GAP;
        for (SettingsLayerElement element : layer.elements()) {
            height += heightOf(element, font, contentWidth) + SettingsLayoutMetrics.ROW_GAP;
        }
        if (form != null) {
            int available = Math.max(ROW_HEIGHT, availableFormHeight);
            formHeight = measureForm(font, contentWidth);
            if (formHeight > available) {
                formHeight = measureForm(font, SettingsScrollbar.contentRightBeforeTrack(contentWidth));
            }
            listHeight = Math.min(formHeight, available);
            height += listHeight;
        } else if (hasRows) {
            int rowFixedHeight = height - visibleRows * ROW_HEIGHT;
            visibleRows = clamp((screenHeight - 2 * PANEL_MARGIN - rowFixedHeight) / ROW_HEIGHT, 1, visibleRows);
            height = rowFixedHeight + visibleRows * ROW_HEIGHT;
        }
        panelHeight = height;
        panelX = (screenWidth - panelWidth) / 2;
        panelY = Math.max(PANEL_MARGIN, (screenHeight - panelHeight) / 2);
        contentX = panelX + SettingsLayoutMetrics.SECTION_PADDING;

        int cursorY = panelY + SettingsLayoutMetrics.SECTION_PADDING
                + font.lineHeight + SettingsLayoutMetrics.SECTION_GAP;
        for (SettingsLayerElement element : layer.elements()) {
            if (element == form) {
                listTop = cursorY;
                int formWidth = scrollbar().contentRight() - contentX;
                int y = listTop;
                for (SettingsLayerElement child : formContents) {
                    y = place(child, font, y, formWidth, this::addFormWidget) + SettingsLayoutMetrics.ROW_GAP;
                }
                positionForm();
                cursorY += listHeight;
            } else {
                cursorY = place(element, font, cursorY, contentWidth, widgetSink);
            }
            cursorY += SettingsLayoutMetrics.ROW_GAP;
        }
        refresh();
    }

    private int measureForm(Font font, int width) {
        int height = 0;
        for (SettingsLayerElement child : formContents) {
            if (child instanceof SettingsLayerElement.Form || child instanceof SettingsLayerElement.List
                    || child instanceof SettingsLayerElement.Checks) {
                throw new IllegalArgumentException("A layer form cannot contain another scrollable region");
            }
            height += heightOf(child, font, width) + SettingsLayoutMetrics.ROW_GAP;
        }
        return Math.max(0, height - SettingsLayoutMetrics.ROW_GAP);
    }

    private void addFormWidget(AbstractWidget widget) {
        formWidgets.add(new FormWidget(widget, widget.getY()));
        formWidgetSet.add(widget);
        widgetSink.accept(widget);
    }

    private void positionForm() {
        for (FormWidget placement : formWidgets) {
            AbstractWidget widget = placement.widget();
            int y = placement.originalY() - listOffset;
            if (widget instanceof SettingsVerticalSliderGroup sliderGroup) {
                sliderGroup.syncPosition(widget.getX(), y, widget.getWidth(), widget.getHeight());
            } else {
                widget.setY(y);
            }
            widget.visible = y < listTop + listHeight && y + widget.getHeight() > listTop;
        }
    }

    void extractWidgetState(GuiGraphicsExtractor graphics, GuiEventListener child, int mouseX, int mouseY, float partialTick) {
        if (!(child instanceof Renderable renderable)) {
            return;
        }
        if (!(child instanceof AbstractWidget widget) || !formWidgetSet.contains(widget)) {
            renderable.extractRenderState(graphics, mouseX, mouseY, partialTick);
            return;
        }
        int clipRight = scrollbar().contentRight();
        if (clipRight <= contentX || listHeight <= 0) {
            return;
        }
        graphics.enableScissor(contentX, listTop, clipRight, listTop + listHeight);
        try {
            renderable.extractRenderState(graphics, mouseX, mouseY, partialTick);
        } finally {
            graphics.disableScissor();
        }
    }

    boolean formViewportContains(double mouseX, double mouseY) {
        return form != null && mouseX >= contentX && mouseX < scrollbar().contentRight()
                && mouseY >= listTop && mouseY < listTop + listHeight;
    }

    boolean isFormWidget(GuiEventListener child) {
        return child instanceof AbstractWidget widget && formWidgetSet.contains(widget);
    }

    /** Rebuild only on a structural change. Ordinary value updates keep the active caret and drag. */
    boolean refresh() {
        if (form != null && !formContents.equals(form.elements())) {
            return true;
        }
        for (Runnable binding : bindings) {
            binding.run();
        }
        if (list != null) {
            refreshRows();
        }
        return false;
    }

    /** Panel frame, title and text content; the controls are drawn by the screen after this. */
    void render(GuiGraphicsExtractor graphics, Font font, SettingsLayerModel layer, int mouseX, int mouseY) {
        graphics.fill(panelX, panelY, panelX + panelWidth, panelY + panelHeight, FRAME_COLOR);
        graphics.outline(panelX, panelY, panelWidth, panelHeight, FRAME_BORDER_COLOR);
        graphics.centeredText(font, UiTexts.toComponent(layer.title()),
                panelX + panelWidth / 2, panelY + SettingsLayoutMetrics.SECTION_PADDING, TITLE_COLOR);
        renderRows(graphics, font, mouseX, mouseY);
        scrollbar().draw(graphics);
        renderEmptyHint(graphics, font);
    }

    /** A click on a row selects it; every other click belongs to the screen's widget pass. */
    boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (!UiMouse.isLeft(button) || !insideList(mouseX, mouseY)) {
            return false;
        }
        SettingsScrollbar bar = scrollbar();
        if (scrollbarDrag.press(bar, mouseX, mouseY, this::setListOffset)) return true;
        if (mouseX >= bar.contentRight()) return true;
        if (list == null) return false; // Checkbox widgets handle their own clicks.
        int index = (int) ((mouseY - listTop) / ROW_HEIGHT) + listOffset;
        if (index < 0 || index >= rowIds.size()) {
            return false;
        }
        list.onSelect().accept(rowIds.get(index));
        return true;
    }

    /** The wheel scrolls the list window only while the pointer is over it. */
    boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        for (SettingsVerticalSliderGroup sliderGroup : verticalSliderGroups) {
            if (sliderGroup.scrollHorizontally(mouseX, mouseY, scrollX, scrollY)) {
                return true;
            }
        }
        if (!insideList(mouseX, mouseY)) {
            return false;
        }
        int step = form == null ? 1 : SettingsLayoutMetrics.ROW_HEIGHT;
        setListOffset(listOffset - (int) Math.signum(scrollY) * step);
        return true;
    }

    private void setListOffset(int offset) {
        int next = scrollState().withOffset(offset).offset();
        if (next != listOffset) {
            listOffset = next;
            if (form != null) {
                positionForm();
            } else if (checkboxes.isEmpty()) {
                rows = rowWidgets();
            } else {
                positionCheckboxes();
            }
        }
    }

    private int rowCount() {
        return checkboxes.isEmpty() ? rowIds.size() : checkboxes.size();
    }

    private void positionCheckboxes() {
        for (int i = 0; i < checkboxes.size(); i++) {
            Checkbox checkbox = checkboxes.get(i);
            int row = i - listOffset;
            checkbox.visible = row >= 0 && row < visibleRows;
            checkbox.setY(listTop + row * ROW_HEIGHT);
        }
    }

    /** Whether a point is inside the panel; the screen closes on a click outside it. */
    boolean contains(double mouseX, double mouseY) {
        return mouseX >= panelX && mouseX < panelX + panelWidth
                && mouseY >= panelY && mouseY < panelY + panelHeight;
    }

    /** The field the window focuses on open, so typing reaches the search box without a click. */
    EditBox initialFocus() {
        return initialFocus;
    }

    private int preferredPanelWidth(SettingsLayerModel layer) {
        long preferred = MAX_PANEL_WIDTH;
        for (SettingsLayerElement element : layer.elements()) {
            if (element instanceof SettingsLayerElement.Form described) {
                for (SettingsLayerElement child : described.elements()) {
                    preferred = Math.max(preferred, preferredElementPanelWidth(child));
                }
            } else {
                preferred = Math.max(preferred, preferredElementPanelWidth(element));
            }
        }
        return (int) Math.min(Integer.MAX_VALUE, preferred);
    }

    private long preferredElementPanelWidth(SettingsLayerElement element) {
        if (element instanceof SettingsLayerElement.VerticalSliderGroup group) {
            return (long) SettingsVerticalSliderGroup.preferredWidth(group)
                    + SettingsLayoutMetrics.SECTION_PADDING * 2L;
        }
        if (element instanceof SettingsLayerElement.VerticalSlider) {
            return (long) VerticalSliderGroupLayout.COLUMN_WIDTH + SettingsLayoutMetrics.SECTION_PADDING * 2L;
        }
        return MAX_PANEL_WIDTH;
    }

    private int fixedLayerHeight(SettingsLayerModel layer, Font font, int width) {
        int height = SettingsLayoutMetrics.SECTION_PADDING * 2
                + font.lineHeight + SettingsLayoutMetrics.SECTION_GAP;
        for (SettingsLayerElement element : layer.elements()) {
            if (element instanceof SettingsLayerElement.Form
                    || element instanceof SettingsLayerElement.VerticalSlider
                    || element instanceof SettingsLayerElement.VerticalSliderGroup) {
                height += SettingsLayoutMetrics.ROW_GAP;
                continue;
            }
            height += heightOf(element, font, width) + SettingsLayoutMetrics.ROW_GAP;
        }
        return height;
    }

    private int heightOf(SettingsLayerElement element, Font font, int width) {
        if (element instanceof SettingsLayerElement.Form) {
            return 0; // Uses the space left after all fixed controls have been measured.
        }
        if (element instanceof SettingsLayerElement.VerticalSliderGroup group) {
            return group.sliders().isEmpty() ? 0 : verticalControlHeight;
        }
        if (element instanceof SettingsLayerElement.VerticalSlider) {
            return verticalControlHeight;
        }
        if (element instanceof SettingsLayerElement.Select || element instanceof SettingsLayerElement.Slider) {
            return SettingsLayoutMetrics.CONTROL_HEIGHT;
        }
        if (element instanceof SettingsLayerElement.Text) {
            return SettingsLayoutMetrics.LABEL_HEIGHT + SettingsLayoutMetrics.ROW_GAP
                    + SettingsLayoutMetrics.CONTROL_HEIGHT;
        }
        if (element instanceof SettingsLayerElement.List described) {
            int height = font.lineHeight + SettingsLayoutMetrics.ROW_GAP + visibleRows * ROW_HEIGHT;
            if (described.searchable()) {
                height += SettingsLayoutMetrics.LABEL_HEIGHT + SettingsLayoutMetrics.ROW_GAP
                        + SettingsLayoutMetrics.CONTROL_HEIGHT + SettingsLayoutMetrics.ROW_GAP;
            }
            return height;
        }
        if (element instanceof SettingsLayerElement.Checks) {
            return font.lineHeight + SettingsLayoutMetrics.ROW_GAP + visibleRows * ROW_HEIGHT;
        }
        if (element instanceof SettingsLayerElement.Actions actions) {
            int columns = actionColumns(actions, width);
            int count = Math.max(1, (actions.actions().size() + columns - 1) / columns);
            return count * SettingsLayoutMetrics.CONTROL_HEIGHT + (count - 1) * SettingsLayoutMetrics.ROW_GAP;
        }
        return font.lineHeight;
    }

    private int place(SettingsLayerElement element, Font font, int cursorY, int width, Consumer<AbstractWidget> sink) {
        if (element instanceof SettingsLayerElement.VerticalSlider slider) {
            placeVerticalSliders(List.of(slider), cursorY, width, font, sink);
            return cursorY + verticalControlHeight;
        }
        if (element instanceof SettingsLayerElement.VerticalSliderGroup group) {
            if (!group.sliders().isEmpty()) {
                placeVerticalSliders(group.sliders(), cursorY, width, font, sink);
            }
            return cursorY + heightOf(group, font, width);
        }
        if (element instanceof SettingsLayerElement.Slider slider) {
            SettingsSlider control = new SettingsSlider(contentX, cursorY, width, ROW_HEIGHT, slider);
            bindings.add(() -> control.syncValue(slider.currentValue()));
            sink.accept(control);
            return cursorY + ROW_HEIGHT;
        }
        if (element instanceof SettingsLayerElement.Select select) {
            Button button = Button.builder(Component.empty(), clicked -> openPicker.accept(select))
                    .pos(contentX, cursorY).size(width, ROW_HEIGHT).build();
            bindings.add(() -> refreshSelect(select, button));
            sink.accept(button);
            return cursorY + ROW_HEIGHT;
        }
        if (element instanceof SettingsLayerElement.Text text) {
            addLabel(text.label(), cursorY, width, sink);
            int inputY = cursorY + SettingsLayoutMetrics.LABEL_HEIGHT + SettingsLayoutMetrics.ROW_GAP;
            EditBox box = new EditBox(font, contentX, inputY, width,
                    SettingsLayoutMetrics.CONTROL_HEIGHT, UiTexts.toComponent(text.hint()));
            box.setMaxLength(TEXT_MAX_LENGTH);
            box.setValue(text.currentValue());
            box.setResponder(text.setter());
            bindings.add(() -> syncInput(box, text.currentValue()));
            sink.accept(box);
            if (initialFocus == null && form == null) {
                initialFocus = box;
            }
            return inputY + SettingsLayoutMetrics.CONTROL_HEIGHT;
        }
        if (element instanceof SettingsLayerElement.List described) {
            int cursor = cursorY;
            if (described.searchable()) {
                SettingsLayerElement.List.Search search = described.search();
                addLabel(search.label(), cursor, width, sink);
                int inputY = cursor + SettingsLayoutMetrics.LABEL_HEIGHT + SettingsLayoutMetrics.ROW_GAP;
                EditBox box = new EditBox(font, contentX, inputY, width,
                        SettingsLayoutMetrics.CONTROL_HEIGHT, UiTexts.toComponent(search.label()));
                box.setMaxLength(TEXT_MAX_LENGTH);
                box.setValue(search.currentTerm());
                box.setResponder(search.setTerm());
                bindings.add(() -> syncInput(box, search.currentTerm()));
                sink.accept(box);
                if (initialFocus == null) {
                    initialFocus = box;
                }
                cursor = inputY + SettingsLayoutMetrics.CONTROL_HEIGHT + SettingsLayoutMetrics.ROW_GAP;
            }
            addLabel(described.title(), cursor, width, sink);
            list = described;
            listTop = cursor + font.lineHeight + SettingsLayoutMetrics.ROW_GAP;
            listHeight = visibleRows * ROW_HEIGHT;
            return listTop + listHeight;
        }
        if (element instanceof SettingsLayerElement.Actions actions) {
            int columns = actionColumns(actions, width);
            int gap = SettingsLayoutMetrics.GAP;
            int buttonWidth = form == null ? Math.min(ACTION_WIDTH, width) : (width + gap) / columns - gap;
            for (int i = 0; i < actions.actions().size(); i++) {
                SettingsLayerElement.Action action = actions.actions().get(i);
                int x = contentX + i % columns * (buttonWidth + gap);
                int y = cursorY + i / columns * (ROW_HEIGHT + SettingsLayoutMetrics.ROW_GAP);
                Button button = Button.builder(UiTexts.toComponent(action.label()), clicked -> runAction(action))
                        .pos(x, y).size(buttonWidth, ROW_HEIGHT).build();
                bindings.add(() -> button.active = action.isEnabled());
                sink.accept(button);
            }
            return cursorY + heightOf(actions, font, width);
        }
        if (element instanceof SettingsLayerElement.Checks checks) {
            addLabel(checks.title(), cursorY, width, sink);
            listTop = cursorY + font.lineHeight + SettingsLayoutMetrics.ROW_GAP;
            listHeight = visibleRows * ROW_HEIGHT;
            for (SettingsLayerElement.Check option : checks.options()) {
                Checkbox checkbox = Checkbox.builder(UiTexts.toComponent(option.label()), font)
                        .pos(contentX, listTop)
                        .maxWidth(Math.max(1, scrollbar().contentRight() - contentX))
                        .selected(option.isSelected())
                        .onValueChange((changed, selected) -> option.setSelected().accept(selected))
                        .build();
                checkboxes.add(checkbox);
                sink.accept(checkbox);
            }
            positionCheckboxes();
            return listTop + listHeight;
        }
        if (element instanceof SettingsLayerElement.Status status) {
            SettingsTextWidget line = new SettingsTextWidget(contentX, cursorY, width, font.lineHeight,
                    Component.empty(), STATUS_COLOR);
            bindings.add(() -> line.setMessage(UiTexts.toComponent(status.currentText())));
            sink.accept(line);
        }
        return cursorY + font.lineHeight;
    }

    private void placeVerticalSliders(List<SettingsLayerElement.VerticalSlider> sliders,
                                      int y, int width, Font font, Consumer<AbstractWidget> sink) {
        SettingsVerticalSliderGroup control = new SettingsVerticalSliderGroup(
                contentX, y, width, verticalControlHeight, sliders, font);
        verticalSliderGroups.add(control);
        sink.accept(control);
    }

    private int verticalControlCount(List<SettingsLayerElement> elements) {
        int count = 0;
        for (SettingsLayerElement element : elements) {
            if (element instanceof SettingsLayerElement.VerticalSlider
                    || (element instanceof SettingsLayerElement.VerticalSliderGroup group
                    && !group.sliders().isEmpty())) {
                count++;
            }
        }
        return count;
    }

    private int actionColumns(SettingsLayerElement.Actions actions, int width) {
        int minWidth = form == null ? ACTION_WIDTH : 64;
        int columns = (width + SettingsLayoutMetrics.GAP) / (minWidth + SettingsLayoutMetrics.GAP);
        return Math.max(1, Math.min(columns, actions.actions().size()));
    }

    private static void refreshSelect(SettingsLayerElement.Select select, Button button) {
        button.active = !select.availableOptions().isEmpty();
        Component label = UiTexts.toComponent(select.label());
        if (!button.active) {
            button.setMessage(Component.translatable("tianshu.gui.settings.option.no_available", label));
            return;
        }
        Component value = UiTexts.toComponent(select.labeler().apply(select.currentValue()));
        button.setMessage(value.getString().isBlank() ? label
                : Component.translatable("tianshu.gui.settings.option.selected", label, value));
    }

    private static void syncInput(EditBox input, String value) {
        if (!input.getValue().equals(value)) {
            input.setValue(value);
        }
    }

    private void refreshRows() {
        List<String> visible = visibleItems(list);
        String selection = list == null ? "" : list.currentSelection();
        if (visible.equals(rowIds) && selection.equals(rowSelection) && !rows.isEmpty()) {
            return;
        }
        rowIds = visible;
        rowSelection = selection;
        listOffset = Math.max(0, Math.min(listOffset, Math.max(0, visible.size() - visibleRows)));
        rows = rowWidgets();
    }

    /**
     * The list filtered by its search term, memoised for the frame loop.
     *
     * <p>{@link #refreshRows()} runs on every frame, and recomputing the filter meant lower-casing every item
     * of the source once per frame. The memo is keyed on the source instance and the term, so a list whose
     * provider returns a fresh instance simply misses (and behaves exactly as before).</p>
     */
    private List<String> visibleItems(SettingsLayerElement.List source) {
        if (source == null) {
            return List.of();
        }
        String term = source.term();
        List<String> items = source.items().get();
        if (cachedFor == source && cachedSource == items && java.util.Objects.equals(cachedTerm, term)) {
            return cachedVisible;
        }
        List<String> computed = source.visibleItems();
        cachedFor = source;
        cachedSource = items;
        cachedTerm = term;
        cachedVisible = computed;
        return computed;
    }

    private List<SettingsListItemWidget> rowWidgets() {
        if (list == null) {
            return List.of();
        }
        String selected = list.currentSelection();
        int visibleCount = Math.min(visibleRows, Math.max(0, rowIds.size() - listOffset));
        int rowWidth = Math.max(1, scrollbar().contentRight() - contentX);
        List<SettingsListItemWidget> widgets = new ArrayList<>(visibleCount);
        for (int row = 0; row < visibleCount; row++) {
            String value = rowIds.get(listOffset + row);
            Component label = Component.literal(value);
            boolean isSelected = value.equals(selected);
            Component shown = isSelected
                    ? Component.translatable("tianshu.gui.settings.list.selected", label)
                    : label;
            widgets.add(new SettingsListItemWidget(contentX, listTop + row * ROW_HEIGHT, rowWidth, ROW_HEIGHT,
                    shown, isSelected ? ROW_SELECTED_COLOR : ROW_COLOR));
        }
        return List.copyOf(widgets);
    }

    private void renderRows(GuiGraphicsExtractor graphics, Font font, int mouseX, int mouseY) {
        if (rows.isEmpty()) {
            return;
        }
        graphics.enableScissor(contentX, listTop, contentX + contentWidth, listTop + listHeight);
        try {
            for (SettingsListItemWidget row : rows) {
                row.extractRenderState(graphics, mouseX, mouseY, 0.0F);
            }
        } finally {
            graphics.disableScissor();
        }
    }

    private SettingsScrollbar scrollbar() {
        return new SettingsScrollbar(contentX + contentWidth, listTop, listHeight, scrollState());
    }

    private ScrollState scrollState() {
        return form == null ? new ScrollState(listOffset, rowCount(), visibleRows)
                : new ScrollState(listOffset, formHeight, listHeight);
    }

    private void renderEmptyHint(GuiGraphicsExtractor graphics, Font font) {
        if (list == null || !rowIds.isEmpty()) {
            return;
        }
        Component hint = UiTexts.toComponent(list.emptyText());
        if (hint.getString().isEmpty()) {
            return;
        }
        graphics.centeredText(font, hint, contentX + contentWidth / 2,
                listTop + (listHeight - font.lineHeight) / 2, EMPTY_COLOR);
    }

    private void addLabel(UiText text, int y, int width, Consumer<AbstractWidget> sink) {
        Component label = UiTexts.toComponent(text);
        if (label.getString().isEmpty()) {
            return;
        }
        sink.accept(new SettingsTextWidget(contentX, y, width,
                SettingsLayoutMetrics.LABEL_HEIGHT, label, LABEL_COLOR));
    }

    private void runAction(SettingsLayerElement.Action action) {
        Runnable handler = action.run();
        boolean closes = action.closesLayer();
        try {
            handler.run();
        } finally {
            // A layer must never stay open because its action threw: closing is the caller's intent.
            if (closes) {
                closeRequest.run();
            }
        }
    }

    private boolean insideList(double mouseX, double mouseY) {
        return listTop > 0
                && mouseX >= contentX && mouseX < contentX + contentWidth
                && mouseY >= listTop && mouseY < listTop + listHeight;
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
