package com.rheinmetal.tianshu.mc.ui.settings;

import com.rheinmetal.tianshu.client.api.settings.SettingsListCard;
import com.rheinmetal.tianshu.mc.ui.settings.UiTexts;
import com.rheinmetal.tianshu.client.settings.layout.SettingsLayout;
import com.rheinmetal.tianshu.client.settings.layout.SettingsLayoutItem;
import com.rheinmetal.tianshu.client.settings.layout.SettingsLayoutMetrics;
import com.rheinmetal.tianshu.client.settings.layout.SettingsViewport;
import com.rheinmetal.tianshu.client.settings.model.SettingsTemplateModel;
import com.rheinmetal.tianshu.mc.ui.settings.TianshuSettingsScreen;
import com.rheinmetal.tianshu.client.api.text.UiText;
import com.rheinmetal.tianshu.api.assembly.SignalFailures;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;

import java.util.List;
import java.util.ArrayList;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

final class VanillaModuleSettingsRenderer implements ModuleSettingsRenderer {
    /**
     * Longest text a single-line entry may hold.
     *
     * <p>Minecraft's {@code EditBox} defaults to 32 characters, which silently truncates anything
     * longer — an API key is longer than that, so leaving the default in place turns a correctly
     * pasted credential into a rejected one with no visible cause.
     */
    private static final int TEXT_ENTRY_MAX_LENGTH = 512;
    private static final int ROW_LABEL_MIN_WIDTH = 88;
    private static final ControlSizing SWITCH_CONTROL = new ControlSizing(48, 56, 60);
    private static final ControlSizing SELECT_CONTROL = new ControlSizing(72, 96, 112);
    private static final ControlSizing SLIDER_CONTROL = new ControlSizing(88, 136, 152);
    private static final int COMPACT_OPTION_MIN_WIDTH = 58;
    private static final int SECTION_BACKGROUND = 0x22000000;
    private static final int SECTION_BORDER_LIGHT = 0x33808080;
    private static final int SECTION_BORDER_DARK = 0x66000000;
    private static final int SECTION_DISABLED_BORDER_LIGHT = 0x22808080;
    private static final int SECTION_DISABLED_BORDER_DARK = 0x44000000;
    private TianshuSettingsScreen screen;
    private Font font;
    private SettingsLayout layout;
    private SettingsViewport viewport;
    private int x;
    private int width;
    private int gridColumn;
    private int gridColumnsOverride;
    private int columnBottomTargetY = -1;
    private final List<SettingsDecoration> decorations = new ArrayList<>();
    private final List<SettingsScrollRegion> scrollRegions = new ArrayList<>();
    private List<AbstractWidget> activeScrollRegionWidgets;
    /** One diagnostic per page for enable predicates that throw; see {@link #enabled(BooleanSupplier)}. */
    private boolean predicateFailureReported;

    @Override
    public SettingsRenderResult render(TianshuSettingsScreen screen, Font font, int x, int y, int width, SettingsViewport viewport, List<SettingsTemplateModel> templates) {
        this.screen = screen;
        this.font = font;
        this.layout = new SettingsLayout(y, viewport);
        this.viewport = viewport;
        this.x = x;
        this.width = width;
        this.gridColumn = 0;
        this.decorations.clear();
        this.scrollRegions.clear();
        for (SettingsTemplateModel template : safeList(templates)) {
            if (template != null) {
                renderTemplate(template);
            }
        }
        return new SettingsRenderResult(layout.contentHeight(), decorations, scrollRegions);
    }

    private void renderTemplate(SettingsTemplateModel template) {
        if (!safeBoolean(template.visible(), true)) {
            return;
        }
        // Written as an instanceof chain rather than a pattern switch: this tree is also compiled for the 1.20.1 and
        // 1.20.4 lines, whose game runs on Java 17, where a pattern switch is not a language feature yet.
        if (template instanceof SettingsTemplateModel.Enable enable) {
            renderEnable(enable);
        } else if (template instanceof SettingsTemplateModel.ToggleGroup group) {
            renderToggleGroup(group);
        } else if (template instanceof SettingsTemplateModel.OptionGroup group) {
            renderOptionGroup(group);
        } else if (template instanceof SettingsTemplateModel.StatusGroup group) {
            renderStatusGroup(group);
        } else if (template instanceof SettingsTemplateModel.ActionGroup group) {
            renderActionGroup(group);
        } else if (template instanceof SettingsTemplateModel.CompoundGroup group) {
            renderCompoundGroup(group);
        } else if (template instanceof SettingsTemplateModel.ListGroup<?> group) {
            renderListGroup(group);
        } else if (template instanceof SettingsTemplateModel.CatalogGroup<?> group) {
            renderCatalogGroup(group);
        } else if (template instanceof SettingsTemplateModel.Columns columns) {
            renderColumns(columns);
        } else if (template instanceof SettingsTemplateModel.TextBlock text) {
            renderTextBlock(text);
        } else if (template instanceof SettingsTemplateModel.Separator ignored) {
            layout.groupGap();
        }
    }

    private void renderEnable(SettingsTemplateModel.Enable enable) {
        boolean active = enabled(enable.enabled());
        renderSection(active, () -> {
                renderControlRow(safeComponent(enable.label(), Component.empty()), active, SWITCH_CONTROL, item -> {
                    CycleButton<Boolean> button = booleanToggleBuilder(safeBoolean(enable.getter(), false))
                        .create(item.controlX(), item.screenY(), item.controlWidth(), SettingsLayoutMetrics.CONTROL_HEIGHT, Component.empty(), (btn, selected) -> {
                            enable.setter().accept(selected);
                            requestSettingsRebuild();
                        });
                    addIfVisible(button, item.row(), active);
                });
        });
    }

    private void renderToggleGroup(SettingsTemplateModel.ToggleGroup group) {
        boolean groupActive = enabled(group.enabled());
        renderSection(groupActive, () -> {
            renderGroupTitle(group.title(), groupActive);
            for (SettingsTemplateModel.ToggleEntry entry : safeList(group.entries())) {
                if (entry == null || !safeBoolean(entry.visible(), true)) {
                    continue;
                }
                boolean active = groupActive && enabled(entry.enabled());
                renderControlRow(safeComponent(entry.label(), Component.empty()), active, SWITCH_CONTROL, item -> {
                    CycleButton<Boolean> button = booleanToggleBuilder(safeBoolean(entry.getter(), false))
                            .create(item.controlX(), item.screenY(), item.controlWidth(), SettingsLayoutMetrics.CONTROL_HEIGHT, Component.empty(), (btn, selected) -> {
                                entry.setter().accept(selected);
                                requestSettingsRebuild();
                            });
                    addIfVisible(button, item.row(), active);
                });
            }
        });
    }

    private void renderOptionGroup(SettingsTemplateModel.OptionGroup group) {
        boolean groupActive = enabled(group.enabled());
        renderSection(groupActive, () -> {
            renderGroupTitle(group.title(), groupActive);
            renderOptionEntries(group.entries(), groupActive, false);
        });
    }

    private void renderOptionEntries(List<SettingsTemplateModel.OptionEntry> entries, boolean groupActive, boolean compact) {
        if (compact) {
            renderCompactOptionEntries(entries, groupActive);
            return;
        }
        int previousOverride = gridColumnsOverride;
        gridColumnsOverride = 0;
        try {
            for (SettingsTemplateModel.OptionEntry entry : safeList(entries)) {
                if (entry == null || !safeBoolean(entry.visible(), true)) {
                    continue;
                }
                boolean active = groupActive && enabled(entry.enabled());
                // An instanceof chain for the same reason renderTemplate uses one: Java 17 lines compile this tree.
                if (entry instanceof SettingsTemplateModel.SelectEntry<?> select) {
                    renderSelect(select, active);
                } else if (entry instanceof SettingsTemplateModel.TextEntry text) {
                    renderTextEntry(text, active);
                } else if (entry instanceof SettingsTemplateModel.SliderEntry slider) {
                    renderSlider(slider, active);
                } else if (entry instanceof SettingsTemplateModel.KeyBindingEntry binding) {
                    renderKeyBinding(binding, active);
                }
            }
            finishGridRow();
        } finally {
            gridColumnsOverride = previousOverride;
        }
    }

    private void renderCompactOptionEntries(List<SettingsTemplateModel.OptionEntry> entries, boolean groupActive) {
        finishGridRow();
        List<SettingsTemplateModel.OptionEntry> visibleEntries = safeList(entries).stream()
                .filter(entry -> entry != null && safeBoolean(entry.visible(), true))
                .toList();
        if (visibleEntries.isEmpty()) {
            return;
        }
        int buttonX = contentX();
        SettingsLayoutItem item = layout.row();
        int columns = Math.min(visibleEntries.size(), Math.max(1, (contentWidth() + SettingsLayoutMetrics.GAP)
                / (COMPACT_OPTION_MIN_WIDTH + SettingsLayoutMetrics.GAP)));
        int buttonWidth = gridCellWidth(columns);
        for (int i = 0; i < visibleEntries.size(); i++) {
            if (i > 0 && i % columns == 0) {
                layout.gap();
                item = layout.row();
                buttonX = contentX();
            }
            var entry = visibleEntries.get(i);
            boolean active = groupActive && enabled(entry.enabled());
            if (entry instanceof SettingsTemplateModel.SelectEntry<?> select) {
                renderCompactSelect(select, active, item, buttonX, buttonWidth);
            } else if (entry instanceof SettingsTemplateModel.TextEntry text) {
                renderCompactTextEntry(text, active, item, buttonX, buttonWidth);
            } else if (entry instanceof SettingsTemplateModel.SliderEntry slider) {
                renderCompactSlider(slider, active, item, buttonX, buttonWidth);
            } else if (entry instanceof SettingsTemplateModel.KeyBindingEntry binding) {
                renderCompactKeyBinding(binding, active, item, buttonX, buttonWidth);
            }
            buttonX += buttonWidth + SettingsLayoutMetrics.GAP;
        }
        layout.gap();
    }

    private <T> void renderSelect(SettingsTemplateModel.SelectEntry<T> select, boolean active) {
        List<T> values = safeList(select.values());
        if (values.isEmpty()) {
            SettingsLayoutItem item = nextGridItem();
            addIfVisible(new SettingsTextWidget(itemX(item), item.screenY(), itemWidth(item), SettingsLayoutMetrics.ROW_HEIGHT, Component.translatable("tianshu.gui.settings.option.no_available", safeComponent(select.label(), Component.empty())), active ? 0xA0A0A0 : 0x606060), item, false);
            return;
        }
        T selected = safeGet(select.getter(), values.get(0));
        if (!values.contains(selected)) {
            selected = values.get(0);
        }
        final T currentValue = selected;
        Component selectedLabel = safeLabel(select.labeler(), currentValue);
        renderControlRow(safeComponent(select.label(), Component.empty()), active, SELECT_CONTROL, item -> {
            Component buttonLabel = selectedLabel;
            Button button = Button.builder(buttonLabel, clicked -> {
                        if (values.size() == 2) {
                            T nextValue = values.get(Objects.equals(values.get(0), currentValue) ? 1 : 0);
                            select.setter().accept(nextValue);
                            if (screen != null) {
                                screen.requestRebuildCurrentPage();
                            }
                        } else {
                            openSelectionPanel(select, currentValue);
                        }
                    })
                    .pos(item.controlX(), item.screenY())
                    .size(item.controlWidth(), SettingsLayoutMetrics.CONTROL_HEIGHT)
                    .build();
            addIfVisible(button, item.row(), active);
        });
    }

    private <T> void renderCompactSelect(SettingsTemplateModel.SelectEntry<T> select, boolean active, SettingsLayoutItem item, int buttonX, int buttonWidth) {
        List<T> values = safeList(select.values());
        if (values.isEmpty()) {
            addIfVisible(new SettingsTextWidget(buttonX, item.screenY(), buttonWidth, SettingsLayoutMetrics.ROW_HEIGHT, Component.translatable("tianshu.gui.settings.option.no_available", safeComponent(select.label(), Component.empty())), active ? 0xA0A0A0 : 0x606060), item, false);
            return;
        }
        T selected = safeGet(select.getter(), values.get(0));
        if (!values.contains(selected)) {
            selected = values.get(0);
        }
        final T currentValue = selected;
        Component selectedLabel = safeLabel(select.labeler(), currentValue);
        Button button = Button.builder(Component.translatable("tianshu.gui.settings.option.selected", safeComponent(select.label(), Component.empty()), selectedLabel), clicked -> {
                    if (values.size() == 2) {
                        T nextValue = values.get(Objects.equals(values.get(0), currentValue) ? 1 : 0);
                        select.setter().accept(nextValue);
                        if (screen != null) {
                            screen.requestRebuildCurrentPage();
                        }
                    } else {
                        openSelectionPanel(select, currentValue);
                    }
                })
                .pos(buttonX, item.screenY())
                .size(buttonWidth, SettingsLayoutMetrics.CONTROL_HEIGHT)
                .build();
        addIfVisible(button, item, active);
    }

    private <T> void openSelectionPanel(SettingsTemplateModel.SelectEntry<T> select, T current) {
        if (screen != null) {
            screen.openSelectionPanel(select.label(), safeList(select.values()), current, select.labeler(), select.setter());
        }
    }

    private void renderTextEntry(SettingsTemplateModel.TextEntry text, boolean active) {
        finishGridRow();
        SettingsLayoutItem label = layout.next(12);
        Component labelComponent = safeComponent(text.label(), Component.empty());
        addIfVisible(new SettingsTextWidget(contentX(), label.screenY(), contentWidth(), SettingsLayoutMetrics.LABEL_HEIGHT, labelComponent, active ? 0xA0A0A0 : 0x606060), label, active);
        SettingsLayoutItem item = layout.row();
        EditBox box = new EditBox(font, contentX(), item.screenY(), Math.min(360, contentWidth()), SettingsLayoutMetrics.CONTROL_HEIGHT, labelComponent);
        box.setMaxLength(TEXT_ENTRY_MAX_LENGTH);
        box.setValue(safeGet(text.getter(), ""));
        box.setResponder(value -> text.setter().accept(value));
        addIfVisible(box, item, active);
        layout.gap();
    }

    private void renderCompactTextEntry(SettingsTemplateModel.TextEntry text, boolean active, SettingsLayoutItem item, int buttonX, int buttonWidth) {
        Component labelComponent = safeComponent(text.label(), Component.empty());
        EditBox box = new EditBox(font, buttonX, item.screenY(), buttonWidth, SettingsLayoutMetrics.CONTROL_HEIGHT, labelComponent);
        box.setMaxLength(TEXT_ENTRY_MAX_LENGTH);
        box.setValue(safeGet(text.getter(), ""));
        box.setResponder(value -> text.setter().accept(value));
        addIfVisible(box, item, active);
    }

    private void renderSlider(SettingsTemplateModel.SliderEntry slider, boolean active) {
        double value = safeGet(slider.getter(), slider.min());
        renderControlRow(safeComponent(slider.label(), Component.empty()), active, SLIDER_CONTROL, item ->
                addIfVisible(new SettingsSlider(item.controlX(), item.screenY(), item.controlWidth(), SettingsLayoutMetrics.CONTROL_HEIGHT, Component.empty(), value, slider.min(), slider.max(), slider.setter(), false), item.row(), active));
    }

    private void renderCompactSlider(SettingsTemplateModel.SliderEntry slider, boolean active, SettingsLayoutItem item, int buttonX, int buttonWidth) {
        double value = safeGet(slider.getter(), slider.min());
        addIfVisible(new SettingsSlider(buttonX, item.screenY(), buttonWidth, SettingsLayoutMetrics.CONTROL_HEIGHT, safeComponent(slider.label(), Component.empty()), value, slider.min(), slider.max(), slider.setter()), item, active);
    }

    private void renderKeyBinding(SettingsTemplateModel.KeyBindingEntry binding, boolean active) {
        KeyMapping mapping = keyMapping(binding.keyMappingName());
        renderControlRow(safeComponent(binding.label(), Component.empty()), active, SELECT_CONTROL, item -> {
            if (mapping == null) {
                addIfVisible(new SettingsTextWidget(item.controlX(), item.screenY(), item.controlWidth(), SettingsLayoutMetrics.ROW_HEIGHT,
                        Component.translatable("tianshu.gui.settings.option.no_available",
                                safeComponent(binding.label(), Component.empty())),
                        active ? 0xA0A0A0 : 0x606060), item.row(), false);
                return;
            }
            addIfVisible(new SettingsKeyBindingButton(item.controlX(), item.screenY(), item.controlWidth(),
                    SettingsLayoutMetrics.CONTROL_HEIGHT, mapping, screen).widget(), item.row(), active);
        });
    }

    private void renderCompactKeyBinding(SettingsTemplateModel.KeyBindingEntry binding, boolean active,
                                         SettingsLayoutItem item, int buttonX, int buttonWidth) {
        KeyMapping mapping = keyMapping(binding.keyMappingName());
        if (mapping == null) {
            addIfVisible(new SettingsTextWidget(buttonX, item.screenY(), buttonWidth, SettingsLayoutMetrics.ROW_HEIGHT,
                    Component.translatable("tianshu.gui.settings.option.no_available",
                            safeComponent(binding.label(), Component.empty())),
                    active ? 0xA0A0A0 : 0x606060), item, false);
            return;
        }
        addIfVisible(new SettingsKeyBindingButton(buttonX, item.screenY(), buttonWidth,
                SettingsLayoutMetrics.CONTROL_HEIGHT, mapping, screen).widget(), item, active);
    }

    private static KeyMapping keyMapping(String keyMappingName) {
        if (keyMappingName == null || keyMappingName.isBlank()) {
            return null;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.options == null) {
            return null;
        }
        for (KeyMapping mapping : minecraft.options.keyMappings) {
            if (mapping != null && keyMappingName.equals(mapping.getName())) {
                return mapping;
            }
        }
        return null;
    }

    private void renderStatusGroup(SettingsTemplateModel.StatusGroup group) {
        boolean groupActive = enabled(group.enabled());
        renderSection(groupActive, () -> {
            renderGroupTitle(group.title(), groupActive);
            renderStatusEntries(group.entries(), groupActive);
        });
    }

    private void renderActionGroup(SettingsTemplateModel.ActionGroup group) {
        boolean groupActive = enabled(group.enabled());
        renderSection(groupActive, () -> {
            renderGroupTitle(group.title(), groupActive);
            renderActionEntries(group.entries(), group.enabled());
        });
    }

    private void renderCompoundGroup(SettingsTemplateModel.CompoundGroup group) {
        boolean groupActive = enabled(group.enabled());
        renderSection(groupActive, () -> {
            renderGroupTitle(group.title(), groupActive);
            renderOptionEntries(group.options(), groupActive, false);
            renderActionEntries(group.actions(), group.enabled());
            renderStatusEntries(group.statuses(), groupActive);
        });
    }

    private void renderActionEntries(List<SettingsTemplateModel.ActionEntry> entries, BooleanSupplier groupEnabled) {
        int buttonX = contentX();
        SettingsLayoutItem item = null;
        int buttonWidth = Math.min(96, contentWidth());
        for (SettingsTemplateModel.ActionEntry entry : safeList(entries)) {
            if (entry == null || !safeBoolean(entry.visible(), true)) {
                continue;
            }
            if (item == null || buttonX + buttonWidth > contentX() + contentWidth()) {
                item = layout.row();
                buttonX = contentX();
            }
            if (item.visible()) {
                BooleanSupplier enabled = () -> enabled(groupEnabled) && enabled(entry.enabled());
                Button button = Button.builder(safeComponent(entry.label(), Component.empty()), clicked -> {
                            if (enabled.getAsBoolean()) {
                                runActionAndRefresh(entry.action());
                            }
                        })
                        .pos(buttonX, item.screenY())
                        .size(buttonWidth, SettingsLayoutMetrics.CONTROL_HEIGHT)
                        .build();
                screen.addActionButton(button, enabled);
            }
            buttonX += buttonWidth + SettingsLayoutMetrics.GAP;
        }
        if (item != null) {
            layout.gap();
        }
    }

    private void renderStatusEntries(List<SettingsTemplateModel.StatusEntry> entries, boolean groupActive) {
        for (SettingsTemplateModel.StatusEntry entry : safeList(entries)) {
            if (entry == null || !safeBoolean(entry.visible(), true)) {
                continue;
            }
            boolean active = groupActive && enabled(entry.enabled());
            SettingsLayoutItem item = nextGridItem();
            addIfVisible(new SettingsTextWidget(itemX(item), item.screenY(), itemWidth(item), SettingsLayoutMetrics.ROW_HEIGHT, Component.translatable("tianshu.gui.settings.status.row", safeComponent(entry.label(), Component.empty()), safeComponent(safeGet(entry.value(), UiText.literal("")), Component.empty())), active ? 0xD0D0D0 : 0x606060), item, active);
        }
    }

    private <T> void renderListGroup(SettingsTemplateModel.ListGroup<T> group) {
        boolean groupActive = enabled(group.enabled());
        renderSection(groupActive, () -> {
            renderGroupTitle(group.title(), groupActive);
            renderListItems(group, groupActive, false, contentWidth());
            renderActionEntries(group.footerActions(), group.enabled());
        });
    }

    private <T> void renderCatalogGroup(SettingsTemplateModel.CatalogGroup<T> group) {
        if (group.scrollable()) {
            renderScrollableCatalogGroup(group);
            return;
        }
        boolean groupActive = enabled(group.enabled());
        renderSection(groupActive, () -> {
            renderGroupTitle(group.title(), groupActive);
            renderOptionEntries(group.controls(), groupActive, true);
            renderListItems(group.list(), groupActive, false, contentWidth());
        });
    }

    private <T> void renderScrollableCatalogGroup(SettingsTemplateModel.CatalogGroup<T> group) {
        boolean groupActive = enabled(group.enabled());
        int sectionTop = layout.cursorY();
        renderSection(groupActive, () -> {
            renderGroupTitle(group.title(), groupActive);
            renderOptionEntries(group.controls(), groupActive, true);
            finishGridRow();
            SettingsLayoutItem listSlot = layout.catalogSlot(sectionTop, columnBottomTargetY);
            if (!listSlot.visible()) {
                return;
            }
            RendererState outerState = saveState();
            List<SettingsDecoration> outerDecorations = new ArrayList<>(decorations);
            decorations.clear();
            int listX = contentX();
            int listWidth = contentWidth();
            int scrollOffset = screen == null ? 0 : screen.scrollOffsetFor(group.id());
            this.x = listX;
            this.width = listWidth;
            this.gridColumn = 0;
            List<AbstractWidget> previousRegionWidgets = activeScrollRegionWidgets;
            activeScrollRegionWidgets = new ArrayList<>();
            try {
                int contentHeight = renderCatalogRows(group.list(), groupActive, listSlot, scrollOffset);
                if (screen != null) {
                    int clamped = screen.registerScrollRegion(group.id(), contentHeight, listSlot.height());
                    if (clamped != scrollOffset) {
                        activeScrollRegionWidgets.clear();
                        renderCatalogRows(group.list(), groupActive, listSlot, clamped);
                    }
                }
                List<SettingsDecoration> regionDecorations = List.copyOf(decorations);
                List<AbstractWidget> regionWidgets = List.copyOf(activeScrollRegionWidgets);
                scrollRegions.add(new SettingsScrollRegion(group.id(), listX, listSlot.screenY(), listWidth, listSlot.height(), contentHeight, listSlot.height(), regionDecorations, regionWidgets));
            } finally {
                activeScrollRegionWidgets = previousRegionWidgets;
                decorations.clear();
                decorations.addAll(outerDecorations);
                restoreState(outerState);
            }
        });
    }

    private <T> int renderCatalogRows(SettingsTemplateModel.ListGroup<T> list, boolean active,
                                       SettingsLayoutItem slot, int offset) {
        viewport = new SettingsViewport(slot.screenY(), slot.screenY() + slot.height(), offset);
        layout = new SettingsLayout(slot.screenY(), viewport);
        // Reserve the track before measuring cards so its appearance cannot change wrapping or scroll height.
        int rowWidth = Math.max(1, SettingsScrollbar.contentRightBeforeTrack(x + width) - contentX());
        renderListItems(list, active, true, rowWidth);
        return layout.contentHeight();
    }

    private <T> void renderListItems(SettingsTemplateModel.ListGroup<T> group, boolean groupActive, boolean allowPartialVisibility, int rowWidth) {
        List<T> items = safeList(safeGet(group.items(), List.of()));
        if (items.isEmpty()) {
            SettingsLayoutItem item = layout.row();
            addIfVisible(new SettingsTextWidget(contentX(), item.screenY(), rowWidth, SettingsLayoutMetrics.ROW_HEIGHT, safeComponent(group.emptyText(), Component.translatable("tianshu.gui.common.no_available_items")), groupActive ? 0xA0A0A0 : 0x606060), item, groupActive);
            return;
        }
        T selected = safeGet(group.selected(), null);
        for (T value : items) {
            boolean active = value == selected || value != null && value.equals(selected);
            List<SettingsTemplateModel.ItemActionEntry<T>> actions = visibleItemActions(group, value);
            int rowX = contentX();
            SettingsListRowLayout row = SettingsListRowLayout.fit(rowWidth, actions.size());
            int bodyWidth = row.bodyWidth();
            SettingsLayoutItem item;
            if (group.carder() != null) {
                SettingsListCard card = safeApply(group.carder(), value, SettingsListCard.text(UiText.literal("")));
                int cardHeight = SettingsListCardWidget.heightFor(font, card, bodyWidth);
                item = allowPartialVisibility ? layout.nextIntersecting(cardHeight) : layout.next(cardHeight);
                // Build the widget only when the row is on screen: its constructor lays the text out, and
                // off-screen rows used to pay for that layout and then be discarded.
                if (item.visible()) {
                    addIfVisible(new SettingsListCardWidget(rowX, item.screenY(), bodyWidth, cardHeight, card, () -> runActionAndRefresh(() -> safeAccept(group.onSelect(), value))), item, groupActive);
                }
            } else {
                Component valueLabel = safeLabel(group.labeler(), value);
                Component label = active ? Component.translatable("tianshu.gui.settings.list.selected", valueLabel) : valueLabel;
                int itemHeight = Math.max(SettingsLayoutMetrics.CONTROL_HEIGHT, SettingsListItemWidget.heightFor(font, label, bodyWidth));
                item = allowPartialVisibility ? layout.nextIntersecting(itemHeight) : layout.next(itemHeight);
                if (item.visible()) {
                    addIfVisible(new SettingsListItemWidget(rowX, item.screenY(), bodyWidth, itemHeight, label, groupActive ? 0xD0D0D0 : 0x606060, () -> runActionAndRefresh(() -> safeAccept(group.onSelect(), value))), item, groupActive);
                }
            }
            int buttonX = rowX + bodyWidth + SettingsLayoutMetrics.GAP;
            for (int i = 0; i < actions.size(); i++) {
                if (row.stacked() && i % row.buttonsPerLine() == 0) {
                    layout.gap();
                    item = allowPartialVisibility ? layout.nextIntersecting(SettingsLayoutMetrics.CONTROL_HEIGHT)
                            : layout.next(SettingsLayoutMetrics.CONTROL_HEIGHT);
                    buttonX = rowX;
                }
                if (item.visible()) {
                    var action = actions.get(i);
                    int buttonY = item.screenY() + (item.height() - SettingsLayoutMetrics.CONTROL_HEIGHT) / 2;
                    Button button = Button.builder(safeComponent(action.label(), Component.empty()), clicked -> runActionAndRefresh(() -> safeAccept(action.action(), value)))
                            .pos(buttonX, buttonY)
                            .size(row.buttonWidth(), SettingsLayoutMetrics.CONTROL_HEIGHT)
                            .build();
                    addIfVisible(button, item, groupActive);
                }
                buttonX += row.buttonWidth() + SettingsLayoutMetrics.GAP;
            }
            layout.gap();
        }
    }

    private void renderTextBlock(SettingsTemplateModel.TextBlock text) {
        boolean active = enabled(text.enabled());
        int color = switch (text.level()) {
            case INFO -> active ? 0xD0D0D0 : 0x606060;
            case WARNING -> active ? 0xFFFF66 : 0x606060;
            case ERROR -> active ? 0xFF6666 : 0x606060;
        };
        renderSection(active, () -> {
            finishGridRow();
            SettingsLayoutItem item = layout.row();
            addIfVisible(new SettingsTextWidget(contentX(), item.screenY(), contentWidth(), SettingsLayoutMetrics.ROW_HEIGHT, safeComponent(text.text(), Component.empty()), color), item, active);
        });
    }

    private void renderColumns(SettingsTemplateModel.Columns columns) {
        if (!enabled(columns.enabled())) {
            return;
        }
        List<Double> weights = safeList(columns.weights());
        List<List<SettingsTemplateModel>> columnTemplates = safeList(columns.columns());
        int count = Math.min(weights.size(), columnTemplates.size());
        if (count <= 0) {
            return;
        }
        finishGridRow();
        int startY = layout.cursorY();
        int gap = SettingsLayoutMetrics.GROUP_GAP;
        int availableWidth = Math.max(1, width - gap * (count - 1));
        double totalWeight = weights.stream().limit(count).mapToDouble(value -> value == null || value <= 0.0D ? 1.0D : value).sum();
        if (totalWeight <= 0.0D) {
            totalWeight = count;
        }

        RendererState state = saveState();
        int columnX = x;
        int remainingWidth = availableWidth;
        double remainingWeight = totalWeight;
        int maxEndY = startY;
        for (int i = 0; i < count; i++) {
            double weight = weights.get(i) == null || weights.get(i) <= 0.0D ? 1.0D : weights.get(i);
            int columnWidth = i == count - 1 ? remainingWidth : Math.max(1, (int) Math.round(remainingWidth * (weight / remainingWeight)));
            restoreForColumn(state, columnX, columnWidth, startY);
            columnBottomTargetY = maxEndY > startY ? Math.max(startY, maxEndY - SettingsLayoutMetrics.SECTION_GAP) : -1;
            for (SettingsTemplateModel template : safeList(columnTemplates.get(i))) {
                if (template != null) {
                    renderTemplate(template);
                }
            }
            maxEndY = Math.max(maxEndY, layout.cursorY());
            columnX += columnWidth + gap;
            remainingWidth = Math.max(1, remainingWidth - columnWidth);
            remainingWeight = Math.max(1.0D, remainingWeight - weight);
        }
        restoreState(state);
        columnBottomTargetY = -1;
        layout.advanceTo(maxEndY);
        layout.groupGap();
    }

    private void renderControlRow(Component label, boolean active, ControlSizing sizing, java.util.function.Consumer<ControlRowItem> controlRenderer) {
        finishGridRow();
        int rowWidth = contentWidth();
        int availableControlWidth = Math.max(1, rowWidth - ROW_LABEL_MIN_WIDTH - SettingsLayoutMetrics.GAP);
        int controlWidth = sizing.resolve(availableControlWidth);
        int rowLabelWidth = Math.max(1, rowWidth - controlWidth - SettingsLayoutMetrics.GAP);
        int controlX = contentX() + rowWidth - controlWidth;
        int rowHeight = SettingsLayoutMetrics.CONTROL_HEIGHT;
        if (font.width(label) > rowLabelWidth) {
            rowHeight = Math.max(rowHeight, SettingsLayoutMetrics.ROW_HEIGHT);
        }
        SettingsLayoutItem row = layout.next(rowHeight);
        addIfVisible(new SettingsTextWidget(contentX(), row.screenY() + Math.max(0, (row.height() - SettingsLayoutMetrics.LABEL_HEIGHT) / 2), rowLabelWidth, SettingsLayoutMetrics.LABEL_HEIGHT, label, active ? 0xA0A0A0 : 0x606060), row, active);
        controlRenderer.accept(new ControlRowItem(row, row.screenY(), controlX, controlWidth));
        layout.gap();
    }

    private void renderGroupTitle(UiText title, boolean active) {
        finishGridRow();
        SettingsLayoutItem item = layout.row();
        addIfVisible(new SettingsTextWidget(contentX(), item.screenY(), contentWidth(), SettingsLayoutMetrics.ROW_HEIGHT, safeComponent(title, Component.empty()), active ? 0xFFFFFF : 0x707070), item, active);
    }

    private void renderSection(boolean active, Runnable content) {
        gridColumn = 0;
        int startY = layout.cursorY();
        layout.sectionPadding();
        content.run();
        finishGridRow();
        layout.sectionPadding();
        int endY = layout.cursorY();
        int screenY = viewport.translateY(startY);
        decorations.add(new SettingsDecoration(
                x,
                screenY,
                width,
                Math.max(1, endY - startY),
                SECTION_BACKGROUND,
                active ? SECTION_BORDER_LIGHT : SECTION_DISABLED_BORDER_LIGHT,
                active ? SECTION_BORDER_DARK : SECTION_DISABLED_BORDER_DARK
        ));
        layout.groupGap();
    }

    private int contentX() {
        return x + SettingsLayoutMetrics.SECTION_PADDING;
    }

    private int contentWidth() {
        return Math.max(1, width - SettingsLayoutMetrics.SECTION_PADDING * 2);
    }

    private SettingsLayoutItem nextGridItem() {
        int columns = gridColumns();
        int cellWidth = gridCellWidth(columns);
        SettingsLayoutItem item = gridColumn == 0 ? layout.row() : layout.peekLastRow();
        SettingsLayoutItem positioned = new SettingsLayoutItem(item.contentY(), item.screenY(), item.height(), item.visible(), gridColumn, cellWidth);
        gridColumn++;
        if (gridColumn >= columns) {
            gridColumn = 0;
            layout.gap();
        }
        return positioned;
    }

    private void finishGridRow() {
        if (gridColumn != 0) {
            gridColumn = 0;
            layout.gap();
        }
    }

    private int gridColumns() {
        if (gridColumnsOverride > 0) {
            return gridColumnsOverride;
        }
        return contentWidth() >= 330 ? 2 : 1;
    }

    private int compactGridColumns(List<SettingsTemplateModel.OptionEntry> entries) {
        int visible = 0;
        for (SettingsTemplateModel.OptionEntry entry : safeList(entries)) {
            if (entry != null && safeBoolean(entry.visible(), true)) {
                visible++;
            }
        }
        if (visible <= 0) {
            return 1;
        }
        int maxByWidth = Math.max(1, contentWidth() / 64);
        return Math.max(1, Math.min(visible, Math.min(5, maxByWidth)));
    }

    private int gridCellWidth(int columns) {
        return columns <= 1 ? contentWidth() : Math.max(1, (contentWidth() - SettingsLayoutMetrics.GAP * (columns - 1)) / columns);
    }

    private int itemX(SettingsLayoutItem item) {
        return contentX() + item.column() * (item.width() + SettingsLayoutMetrics.GAP);
    }

    private int itemWidth(SettingsLayoutItem item) {
        return Math.max(1, item.width());
    }

    private CycleButton.Builder<Boolean> booleanToggleBuilder(boolean selected) {
        return CycleButton.booleanBuilder(
                        Component.translatable("tianshu.gui.common.on"),
                        Component.translatable("tianshu.gui.common.off"))
                .withInitialValue(selected)
                .displayOnlyValue();
    }

    private record ControlRowItem(SettingsLayoutItem row, int screenY, int controlX, int controlWidth) {}

    private record ControlSizing(int minWidth, int preferredWidth, int maxWidth) {
        private int resolve(int availableWidth) {
            int boundedPreferred = Math.max(minWidth, Math.min(preferredWidth, maxWidth));
            int boundedAvailable = Math.max(1, Math.min(availableWidth, maxWidth));
            return Math.max(Math.min(minWidth, maxWidth), Math.min(boundedPreferred, boundedAvailable));
        }
    }

    private RendererState saveState() {
        return new RendererState(layout, viewport, x, width, gridColumn, columnBottomTargetY);
    }

    private void restoreForColumn(RendererState state, int columnX, int columnWidth, int startY) {
        this.layout = new SettingsLayout(startY, viewport);
        this.x = columnX;
        this.width = columnWidth;
        this.gridColumn = 0;
    }

    private void restoreState(RendererState state) {
        this.layout = state.layout();
        this.viewport = state.viewport();
        this.x = state.x();
        this.width = state.width();
        this.gridColumn = state.gridColumn();
        this.columnBottomTargetY = state.columnBottomTargetY();
    }

    private record RendererState(SettingsLayout layout, SettingsViewport viewport, int x, int width, int gridColumn, int columnBottomTargetY) {}

    private <T> List<SettingsTemplateModel.ItemActionEntry<T>> visibleItemActions(SettingsTemplateModel.ListGroup<T> group, T item) {
        List<SettingsTemplateModel.ItemActionEntry<T>> entries = safeList(safeApply(group.itemActions(), item, List.of()));
        return entries.stream()
                .filter(action -> action != null && visible(action.visible(), item)
                        && enabled(() -> action.enabled() == null || action.enabled().test(item)))
                .toList();
    }

    private <T> Component safeLabel(Function<T, UiText> function, T value) {
        try {
            UiText label = function == null ? null : function.apply(value);
            return label == null ? Component.literal(String.valueOf(value)) : UiTexts.toComponent(label);
        } catch (RuntimeException ignored) {
            return Component.literal(String.valueOf(value));
        }
    }

    private void safeRun(Runnable action) {
        if (action != null) {
            action.run();
        }
    }

    private void runActionAndRefresh(Runnable action) {
        try {
            safeRun(action);
        } catch (RuntimeException exception) {
            if (screen != null) {
                screen.showActionFailure(exception);
            }
        } finally {
            if (screen != null) {
                screen.requestRebuildCurrentPage();
            }
        }
    }

    private void requestSettingsRebuild() {
        if (screen != null) {
            screen.requestRebuildCurrentPage();
        }
    }

    private <T> void safeAccept(Consumer<T> action, T value) {
        if (action != null) {
            action.accept(value);
        }
    }

    private <T> boolean visible(Predicate<T> predicate, T value) {
        try {
            return predicate == null || predicate.test(value);
        } catch (RuntimeException ignored) {
            return true;
        }
    }

    private <T, R> R safeApply(Function<T, R> function, T value, R fallback) {
        try {
            R result = function == null ? fallback : function.apply(value);
            return result == null ? fallback : result;
        } catch (RuntimeException ignored) {
            return fallback;
        }
    }

    /**
     * Enable state of one control.
     *
     * <p>A predicate that cannot answer must not claim its control is usable. The page outlives the module it
     * describes for a moment: at logout the services are unregistered before the screen closes, a predicate that
     * calls {@code requireService} throws, and treating that as "enabled" lit buttons whose action had nothing
     * left to act on. Visibility is the opposite question and keeps failing open, so a row whose visibility cannot
     * be read is still shown.</p>
     *
     * <p>The failure is reported once per page: one line names the defect, a stream of identical lines would only
     * bury it.</p>
     */
    private boolean enabled(BooleanSupplier supplier) {
        if (supplier == null) {
            return true;
        }
        try {
            return supplier.getAsBoolean();
        } catch (RuntimeException failure) {
            if (!predicateFailureReported) {
                predicateFailureReported = true;
                SignalFailures.report("settings", "enabled predicate", failure);
            }
            return false;
        }
    }

    private boolean safeBoolean(BooleanSupplier supplier, boolean fallback) {
        try {
            return supplier == null ? fallback : supplier.getAsBoolean();
        } catch (RuntimeException ignored) {
            return fallback;
        }
    }

    private <T> T safeGet(Supplier<T> supplier, T fallback) {
        try {
            T value = supplier == null ? fallback : supplier.get();
            return value == null ? fallback : value;
        } catch (RuntimeException ignored) {
            return fallback;
        }
    }

    private <T> List<T> safeList(List<T> values) {
        return values == null ? List.of() : values;
    }

    private Component safeComponent(UiText value, Component fallback) {
        return value == null ? fallback : UiTexts.toComponent(value);
    }

    private void addIfVisible(AbstractWidget widget, SettingsLayoutItem item, boolean active) {
        if (item.visible()) {
            widget.active = active;
            if (activeScrollRegionWidgets != null) {
                activeScrollRegionWidgets.add(widget);
            } else {
                screen.addSettingsWidget(widget);
            }
        }
    }
}
