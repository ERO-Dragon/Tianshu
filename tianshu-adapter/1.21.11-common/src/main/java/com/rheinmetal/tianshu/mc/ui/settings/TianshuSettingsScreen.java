package com.rheinmetal.tianshu.mc.ui.settings;

import com.mojang.blaze3d.platform.InputConstants;
import com.rheinmetal.tianshu.client.api.settings.ModuleSettingsContext;
import com.rheinmetal.tianshu.client.settings.layout.SettingsLayoutMetrics;
import com.rheinmetal.tianshu.mc.ui.settings.UiTexts;
import com.rheinmetal.tianshu.client.api.settings.TextBlockLevel;
import com.rheinmetal.tianshu.client.settings.layout.ScrollState;
import com.rheinmetal.tianshu.mc.ui.settings.SettingsScreenChrome;
import com.rheinmetal.tianshu.client.settings.layout.SettingsScreenLayout;
import com.rheinmetal.tianshu.client.settings.layout.SettingsViewport;
import com.rheinmetal.tianshu.client.settings.model.ModuleSettingsCategory;
import com.rheinmetal.tianshu.client.settings.model.ModuleSettingsPanelModel;
import com.rheinmetal.tianshu.client.settings.registry.TianshuSettingsRegistry;
import com.rheinmetal.tianshu.client.settings.registry.TianshuSettingsRegistrySource;
import com.rheinmetal.tianshu.mc.ui.settings.ModuleSettingsRenderer;
import com.rheinmetal.tianshu.mc.ui.settings.ModuleSettingsRendererProvider;
import com.rheinmetal.tianshu.mc.ui.settings.SettingsDecoration;
import com.rheinmetal.tianshu.mc.ui.settings.SettingsRenderResult;
import com.rheinmetal.tianshu.mc.ui.settings.SettingsScrollRegion;
import com.rheinmetal.tianshu.mc.ui.settings.VanillaModuleSettingsRendererProvider;
import com.rheinmetal.tianshu.client.settings.session.SettingsCoordinator;
import com.rheinmetal.tianshu.client.settings.session.SettingsSaveResult;
import com.rheinmetal.tianshu.client.settings.global.GlobalDebugSettingsSession;
import com.rheinmetal.tianshu.client.api.text.UiText;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

import java.util.List;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

public final class TianshuSettingsScreen extends Screen implements SettingsRenderHost {
    private static final Component TITLE = Component.translatable("tianshu.gui.settings.title");
    private static final Component LEFT_TITLE = Component.translatable("tianshu.gui.settings.modules");
    private static final Component SAVE = Component.translatable("tianshu.gui.settings.action.save");
    private static final Component CLOSE = Component.translatable("tianshu.gui.settings.action.close");
    private static final int SCROLL_STEP = 24;

    private final ModuleSettingsContext context;
    private final TianshuSettingsRegistry registry;
    private final ModuleSettingsRendererProvider rendererProvider;
    private final GlobalDebugSettingsSession debugSession;
    /** Where closing goes: the screen this one was opened over, or the game when it was opened from nothing. */
    private final Screen returnScreen;
    private final SettingsScreenChrome chrome = new SettingsScreenChrome();
    private String selectedModuleId;
    private ScrollState rightPanelScroll = new ScrollState(0, 0, 0);
    private List<SettingsDecoration> rightPanelDecorations = List.of();
    private List<SettingsScrollRegion> rightPanelScrollRegions = List.of();
    private final Map<String, ScrollState> nestedScrollStates = new ConcurrentHashMap<>();
    /** Frame-stable layout and per-region clip rectangles: both were rebuilt several times per frame. */
    private SettingsScreenLayout cachedLayout;
    private int cachedLayoutWidth = -1;
    private int cachedLayoutHeight = -1;
    private final Map<SettingsScrollRegion, VisibleRegion> visibleRegionCache = new java.util.IdentityHashMap<>();
    private Button saveButton;
    private final List<Runnable> actionStateUpdates = new ArrayList<>();
    private SelectionPanel<?> selectionPanel;
    private final SettingsScrollbar.Drag scrollbarDrag = new SettingsScrollbar.Drag();
    private int navigationOffset;
    private boolean rebuildQueued;
    /** The key row currently waiting for input; the screen routes the next key or click to it. */
    private SettingsKeyBindingButton armedKeyBinding;

    public TianshuSettingsScreen(ModuleSettingsContext context, TianshuSettingsRegistry registry, ModuleSettingsRendererProvider rendererProvider, GlobalDebugSettingsSession debugSession, Screen returnScreen) {
        super(TITLE);
        this.context = context;
        this.registry = registry;
        this.rendererProvider = rendererProvider;
        this.debugSession = debugSession;
        this.returnScreen = returnScreen;
    }

    public static TianshuSettingsScreen create(ModuleSettingsContext context, TianshuSettingsRegistrySource registrySource, ModuleSettingsRendererProvider rendererProvider, GlobalDebugSettingsSession debugSession, Screen returnScreen) {
        TianshuSettingsRegistry registry = new TianshuSettingsRegistry();
        registrySource.contribute(registry, context);
        return new TianshuSettingsScreen(context, registry, rendererProvider, debugSession, returnScreen);
    }

    @Override
    protected void init() {
        scrollbarDrag.release(0);
        rebuildCurrentPage();
    }

    /**
     * The page layout for the current window size.
     *
     * <p>{@link #render} asks for it several times per frame —frame, decorations, widgets, overlay —and every
     * ask used to build a fresh {@link SettingsScreenLayout}. The size only changes on resize, so one cached
     * instance per size is enough; the per-region clip rectangles are derived from it and are dropped with it.</p>
     */
    private SettingsScreenLayout pageLayout() {
        if (cachedLayout == null || cachedLayoutWidth != width || cachedLayoutHeight != height) {
            cachedLayout = chrome.layout(width, height);
            cachedLayoutWidth = width;
            cachedLayoutHeight = height;
            visibleRegionCache.clear();
        }
        return cachedLayout;
    }

    public void rebuildCurrentPage() {
        rebuildQueued = false;
        armedKeyBinding = null;
        clearWidgets();
        actionStateUpdates.clear();
        // The scroll regions below are new objects; clips cached against the old ones are unreachable.
        visibleRegionCache.clear();
        rightPanelDecorations = List.of();
        rightPanelScrollRegions = List.of();
        List<ModuleSettingsCategory> categories = registry.categories();
        SettingsScreenLayout layout = pageLayout();
        if (categories.isEmpty()) {
            // A kernel-only install has no module pages, but the screen still needs a way out: keep the footer
            // instead of returning with an empty page that can only be left with Esc.
            addBottomActions(layout);
            return;
        }
        ModuleSettingsCategory selected = selectedModuleId == null ? categories.get(0) : registry.find(selectedModuleId);
        if (selected == null) {
            selected = categories.get(0);
        }
        selectedModuleId = selected.moduleId();

        addRenderableWidget(new SettingsNavigationWidget(layout.leftX(), layout.leftListTop(), layout.leftWidth(), layout.leftListHeight(), categories, selectedModuleId, category -> {
            selectedModuleId = category.moduleId();
            rightPanelScroll = rightPanelScroll.withOffset(0);
            rebuildCurrentPage();
        }, moduleId -> context.settingsCoordinator().dirty(moduleId), scrollbarDrag,
                () -> navigationOffset, offset -> navigationOffset = offset));

        ModuleSettingsPanelModel panel = new ModuleSettingsPanelModel();
        buildPanel(selected, panel);
        ModuleSettingsRenderer renderer = rendererProvider.createRenderer(context);
        SettingsViewport viewport = new SettingsViewport(layout.viewportTop(), layout.viewportBottom(), rightPanelScroll.offset());
        int contentX = layout.rightX() + 6;
        int contentRight = SettingsScrollbar.contentRightBeforeTrack(chrome.scrollbar(layout, rightPanelScroll).right());
        SettingsRenderResult result = renderer.render(this, font, contentX, layout.viewportTop() + 4,
                Math.max(1, contentRight - contentX), viewport, panel.templates());
        rightPanelScroll = rightPanelScroll.withMetrics(result.contentHeight(), viewport.height());
        rightPanelDecorations = result.decorations();
        rightPanelScrollRegions = result.scrollRegions();
        pruneNestedScrollStates(rightPanelScrollRegions);

        addBottomActions(layout);
    }

    public void requestRebuildCurrentPage() {
        if (rebuildQueued) {
            return;
        }
        rebuildQueued = true;
        Minecraft.getInstance().execute(() -> {
            if (Minecraft.getInstance().screen == this) {
                rebuildCurrentPage();
            } else {
                rebuildQueued = false;
            }
        });
    }

    public void showExternalStatus(UiText message, long durationMillis) {
        context.showStatus(message, durationMillis);
    }

    private void buildPanel(ModuleSettingsCategory selected, ModuleSettingsPanelModel panel) {
        try {
            selected.panelFactory().build(panel, context);
        } catch (RuntimeException exception) {
            panel.text(
                    "settings.module.unavailable",
                    UiText.key("tianshu.gui.settings.status.module_unavailable", exception.getMessage()),
                    TextBlockLevel.ERROR
            );
            context.showStatus(UiText.key("tianshu.gui.settings.status.module_unavailable_short"), 4000);
        }
    }

    private void addBottomActions(SettingsScreenLayout layout) {
        int margin = 8;
        int debugWidth = debugSession == null ? 0 : 110;
        int buttonHeight = 20;
        int gap = 8;
        int y = layout.actionsY();
        int debugX = width - margin - debugWidth;
        int actionSpaceWidth = Math.max(1, debugX - gap - margin);
        int buttonWidth = Math.max(1, Math.min(98, (actionSpaceWidth - gap) / 2));
        int totalWidth = buttonWidth * 2 + gap;
        int x = margin + Math.max(0, (actionSpaceWidth - totalWidth) / 2);

        Button closeButton = Button.builder(CLOSE, button -> onClose())
                .pos(x, y)
                .size(buttonWidth, buttonHeight)
                .build();
        addRenderableWidget(closeButton);

        saveButton = Button.builder(SAVE, button -> saveAll())
                .pos(x + buttonWidth + gap, y)
                .size(buttonWidth, buttonHeight)
                .build();
        saveButton.active = coordinator().canSave();
        addRenderableWidget(saveButton);

        if (debugSession == null) {
            return;
        }
        Button debugButton = Button.builder(debugLabel(), button -> {
                    debugSession.toggle();
                    rebuildCurrentPage();
                })
                .pos(debugX, y)
                .size(debugWidth, buttonHeight)
                .build();
        addRenderableWidget(debugButton);
    }

    private Component debugLabel() {
        return Component.translatable(debugSession.enabled()
                ? "tianshu.gui.settings.debug.enabled"
                : "tianshu.gui.settings.debug.disabled");
    }

    private SettingsCoordinator coordinator() {
        return context.settingsCoordinator();
    }

    private void saveAll() {
        SettingsSaveResult result = context.settingsCoordinator().saveAll();
        showSaveResult(result);
        rebuildCurrentPage();
    }

    private void showSaveResult(SettingsSaveResult result) {
        if (result == null) {
            showStatus(UiText.key("tianshu.gui.settings.status.no_result"));
            return;
        }
        if (!result.success()) {
            showStatus(UiTexts.isEmpty(result.message()) ? UiText.key("tianshu.gui.settings.status.failed") : result.message());
            return;
        }
        if (result.requiresRestart()) {
            showStatus(UiText.key("tianshu.gui.settings.status.requires_restart", result.message()));
        } else if (result.requiresReload()) {
            showStatus(UiText.key("tianshu.gui.settings.status.requires_reload", result.message()));
        } else {
            showStatus(UiTexts.isEmpty(result.message()) ? UiText.key("tianshu.gui.settings.status.completed") : result.message());
        }
    }

    private void showStatus(UiText message) {
        context.showStatus(message, 3000);
    }

    public void addSettingsWidget(AbstractWidget widget) {
        addRenderableWidget(widget);
    }

    void addActionButton(Button button, BooleanSupplier enabled) {
        trackActionState(() -> button.active = enabled.getAsBoolean());
        addSettingsWidget(button);
    }

    @Override
    public AbstractWidget keyBindingRow(int x, int y, int width, KeyMapping mapping) {
        return new SettingsKeyBindingButton(x, y, width, SettingsLayoutMetrics.CONTROL_HEIGHT, mapping, this).widget();
    }

    @Override
    public void trackActionState(Runnable update) {
        update.run();
        actionStateUpdates.add(update);
    }

    @Override
    public void tick() {
        super.tick();
        actionStateUpdates.forEach(Runnable::run);
    }

    public int scrollOffsetFor(String regionId) {
        if (regionId == null || regionId.isBlank()) {
            return 0;
        }
        ScrollState state = nestedScrollStates.get(regionId);
        return state == null ? 0 : state.offset();
    }

    public int registerScrollRegion(String regionId, int contentHeight, int viewportHeight) {
        if (regionId == null || regionId.isBlank()) {
            return 0;
        }
        return nestedScrollStates.compute(regionId, (ignored, current) -> current == null
                ? new ScrollState(0, contentHeight, viewportHeight)
                : current.withMetrics(contentHeight, viewportHeight)).offset();
    }

    public <T> void openSelectionPanel(UiText title, List<T> values, T selected, Function<T, UiText> labeler, Consumer<T> onSelect) {
        selectionPanel = new SelectionPanel<>(title, values, selected, labeler, value -> {
            if (onSelect != null) {
                onSelect.accept(value);
            }
            selectionPanel = null;
            rebuildCurrentPage();
        });
    }

    public void showActionFailure(RuntimeException exception) {
        UiText message = exception == null || exception.getMessage() == null || exception.getMessage().isBlank()
                ? UiText.key("tianshu.gui.settings.status.action_failed")
                : UiText.key("tianshu.gui.settings.status.action_failed_with_reason", exception.getMessage());
        context.showStatus(message, 4000);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (selectionPanel != null) {
            selectionPanel.mouseScrolled(scrollY);
            return true;
        }
        SettingsScreenLayout layout = pageLayout();
        int delta = -(int) Math.signum(scrollY) * SCROLL_STEP;
        for (SettingsScrollRegion region : rightPanelScrollRegions) {
            if (visibleRegionContains(layout, region, mouseX, mouseY) && region.canScroll()) {
                ScrollState current = nestedScrollStates.get(region.id());
                if (current == null) {
                    current = new ScrollState(0, region.contentHeight(), region.viewportHeight());
                }
                ScrollState next = current.withOffset(current.offset() + delta);
                if (next.offset() == current.offset()) {
                    continue;
                }
                nestedScrollStates.put(region.id(), next);
                // Coalesced, not immediate: a high-resolution wheel delivers several events in one frame, and a
                // full page rebuild per notch was the one place this screen dropped frames.
                requestRebuildCurrentPage();
                return true;
            }
        }
        if (layout.containsRightPanel(mouseX, mouseY) && rightPanelScroll.canScroll()) {
            ScrollState next = rightPanelScroll.withOffset(rightPanelScroll.offset() + delta);
            if (next.offset() != rightPanelScroll.offset()) {
                rightPanelScroll = next;
                requestRebuildCurrentPage();
            }
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public void renderBackground(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        super.renderBackground(guiGraphics, mouseX, mouseY, partialTick);
        SettingsScreenLayout layout = pageLayout();
        chrome.drawFrame(guiGraphics, layout);
        drawRightPanelDecorationBackgrounds(guiGraphics, layout);
    }

    @Override
    public void render(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        int contentMouseX = selectionPanel == null ? mouseX : Integer.MIN_VALUE;
        int contentMouseY = selectionPanel == null ? mouseY : Integer.MIN_VALUE;
        clearPointerFocus(contentMouseX, contentMouseY);
        updateActionStates();
        super.render(guiGraphics, contentMouseX, contentMouseY, partialTick);
        SettingsScreenLayout layout = pageLayout();
        renderScrollRegionWidgets(guiGraphics, contentMouseX, contentMouseY, partialTick);
        drawRightPanelDecorationBorders(guiGraphics, layout);
        chrome.drawForeground(guiGraphics, font, width, height, TITLE, LEFT_TITLE, selectedCategory(), statusMessage());
        if (registry.categories().isEmpty()) {
            drawEmptyState(guiGraphics, layout);
        }
        chrome.drawOverlay(guiGraphics, layout, rightPanelScroll);
        if (selectionPanel != null) {
            selectionPanel.render(guiGraphics, font, width, height, mouseX, mouseY);
        }
    }

    /** Called by a key row when it starts waiting for input. */
    public void armKeyCapture(SettingsKeyBindingButton button) {
        this.armedKeyBinding = button;
    }

    @Override
    public boolean mouseClicked(net.minecraft.client.input.MouseButtonEvent event, boolean doubleClick) {
        double mouseX = event.x();
        double mouseY = event.y();
        int button = event.button();
        // While a key row waits for input, the next click is the binding itself, not a click on a control.
        if (armedKeyBinding != null) {
            if (armedKeyBinding.isCapturing()) {
                return armedKeyBinding.capture(InputConstants.Type.MOUSE.getOrCreate(button));
            }
            armedKeyBinding = null;
        }
        if (selectionPanel != null) {
            if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) selectionPanel.mouseClicked(mouseX, mouseY);
            return true;
        }
        SettingsScreenLayout layout = pageLayout();
        if (button == 0 && scrollbarDrag.press(chrome.scrollbar(layout, rightPanelScroll), mouseX, mouseY, offset -> {
            rightPanelScroll = rightPanelScroll.withOffset(offset);
            requestRebuildCurrentPage();
        })) return true;
        for (SettingsScrollRegion region : rightPanelScrollRegions) {
            if (!visibleRegionContains(layout, region, mouseX, mouseY)) {
                continue;
            }
            if (button == 0 && region.canScroll() && scrollbarDrag.press(regionScrollbar(region, visibleRegion(layout, region)),
                    mouseX, mouseY, offset -> {
                        nestedScrollStates.computeIfPresent(region.id(), (id, state) -> state.withOffset(offset));
                        requestRebuildCurrentPage();
                    })) return true;
            if (mouseX >= SettingsScrollbar.contentRightBeforeTrack(visibleRegion(layout, region).right())) return true;
            for (AbstractWidget widget : region.widgets()) {
                if (widget.mouseClicked(event, doubleClick)) {
                    return true;
                }
            }
            return true;
        }
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public boolean mouseReleased(net.minecraft.client.input.MouseButtonEvent event) {
        double mouseX = event.x();
        double mouseY = event.y();
        int button = event.button();
        if (scrollbarDrag.release(button)) {
            setDragging(false);
            return true;
        }
        if (selectionPanel != null) {
            return true;
        }
        return super.mouseReleased(event);
    }

    @Override
    public boolean mouseDragged(net.minecraft.client.input.MouseButtonEvent event, double dragX, double dragY) {
        double mouseX = event.x();
        double mouseY = event.y();
        int button = event.button();
        if (scrollbarDrag.drag(mouseY, button)) return true;
        if (selectionPanel != null) {
            return true;
        }
        return super.mouseDragged(event, dragX, dragY);
    }

    @Override
    public boolean keyPressed(net.minecraft.client.input.KeyEvent event) {
        int keyCode = event.key();
        int modifiers = event.modifiers();
        // A key row that is waiting for input consumes the next key, Escape included; the screen must not
        // close or hand it to a widget while the capture is armed.
        if (armedKeyBinding != null) {
            if (armedKeyBinding.isCapturing()) {
                if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                    armedKeyBinding.cancelCapture();
                    return true;
                }
                return armedKeyBinding.capture(InputConstants.getKey(event));
            }
            armedKeyBinding = null;
        }
        if (selectionPanel != null) {
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                selectionPanel = null;
            }
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public boolean charTyped(net.minecraft.client.input.CharacterEvent event) {
        // The key press that just bound itself must not also type into a focused field.
        if (armedKeyBinding != null && armedKeyBinding.isCapturing()) {
            return true;
        }
        if (selectionPanel != null) {
            return true;
        }
        return super.charTyped(event);
    }

    private void updateActionStates() {
        if (saveButton != null) {
            saveButton.active = coordinator().canSave();
        }
    }

    private void clearPointerFocus(int mouseX, int mouseY) {
        if (isDragging()) return;
        for (var child : children()) {
            if (child instanceof AbstractWidget widget && !(widget instanceof EditBox) && widget.isFocused() && !widget.isMouseOver(mouseX, mouseY)) {
                widget.setFocused(false);
            }
        }
    }

    private void drawRightPanelDecorationBackgrounds(GuiGraphics guiGraphics, SettingsScreenLayout layout) {
        guiGraphics.enableScissor(layout.rightX() + 1, layout.viewportTop(), layout.rightX() + layout.rightWidth() - 1, layout.viewportBottom());
        try {
            for (SettingsDecoration decoration : rightPanelDecorations) {
                decoration.drawBackground(guiGraphics);
            }
        } finally {
            guiGraphics.disableScissor();
        }
        for (SettingsScrollRegion region : rightPanelScrollRegions) {
            drawScrollRegionDecorations(guiGraphics, region, true);
        }
    }

    private void drawRightPanelDecorationBorders(GuiGraphics guiGraphics, SettingsScreenLayout layout) {
        guiGraphics.enableScissor(layout.rightX() + 1, layout.viewportTop(), layout.rightX() + layout.rightWidth() - 1, layout.viewportBottom());
        try {
            for (SettingsDecoration decoration : rightPanelDecorations) {
                decoration.drawBorder(guiGraphics);
            }
        } finally {
            guiGraphics.disableScissor();
        }
        for (SettingsScrollRegion region : rightPanelScrollRegions) {
            drawScrollRegionDecorations(guiGraphics, region, false);
            drawScrollRegionScrollbar(guiGraphics, region);
        }
    }

    private void renderScrollRegionWidgets(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        SettingsScreenLayout layout = pageLayout();
        for (SettingsScrollRegion region : rightPanelScrollRegions) {
            VisibleRegion visible = visibleRegion(layout, region);
            if (visible == null) {
                continue;
            }
            int contentRight = Math.max(visible.left(), SettingsScrollbar.contentRightBeforeTrack(visible.right()));
            guiGraphics.enableScissor(visible.left(), visible.top(), contentRight, visible.bottom());
            try {
                for (AbstractWidget widget : region.widgets()) {
                    widget.render(guiGraphics, mouseX, mouseY, partialTick);
                }
            } finally {
                guiGraphics.disableScissor();
            }
        }
    }

    private void drawScrollRegionDecorations(GuiGraphics guiGraphics, SettingsScrollRegion region, boolean background) {
        SettingsScreenLayout layout = pageLayout();
        VisibleRegion visible = visibleRegion(layout, region);
        if (visible == null) {
            return;
        }
        guiGraphics.enableScissor(visible.left(), visible.top(), visible.right(), visible.bottom());
        try {
            for (SettingsDecoration decoration : region.decorations()) {
                if (background) {
                    decoration.drawBackground(guiGraphics);
                } else {
                    decoration.drawBorder(guiGraphics);
                }
            }
        } finally {
            guiGraphics.disableScissor();
        }
    }

    private void drawScrollRegionScrollbar(GuiGraphics guiGraphics, SettingsScrollRegion region) {
        VisibleRegion visible = visibleRegion(pageLayout(), region);
        if (visible != null && region.canScroll()) regionScrollbar(region, visible).draw(guiGraphics);
    }

    private SettingsScrollbar regionScrollbar(SettingsScrollRegion region, VisibleRegion visible) {
        ScrollState scroll = nestedScrollStates.get(region.id());
        return new SettingsScrollbar(visible.right(), visible.top(), visible.bottom() - visible.top(), scroll);
    }

    private boolean visibleRegionContains(SettingsScreenLayout layout, SettingsScrollRegion region, double mouseX, double mouseY) {
        VisibleRegion visible = visibleRegion(layout, region);
        return visible != null && visible.contains(mouseX, mouseY);
    }

    /**
     * The on-screen clip of one scroll region, memoised for the frame.
     *
     * <p>The same region is clipped three times per frame (background, border, widgets) and used again for hit
     * testing; the cache is keyed to the region instance and dropped whenever the layout or the regions change.</p>
     */
    private VisibleRegion visibleRegion(SettingsScreenLayout layout, SettingsScrollRegion region) {
        VisibleRegion cached = visibleRegionCache.get(region);
        if (cached != null) {
            return cached;
        }
        int left = Math.max(region.x(), layout.rightX() + 1);
        int right = Math.min(region.x() + region.width(), layout.rightX() + layout.rightWidth() - 1);
        int top = Math.max(region.y(), layout.viewportTop());
        int bottom = Math.min(region.y() + region.height(), layout.viewportBottom());
        if (right <= left || bottom <= top) {
            return null;
        }
        VisibleRegion computed = new VisibleRegion(left, top, right, bottom);
        visibleRegionCache.put(region, computed);
        return computed;
    }

    private void pruneNestedScrollStates(List<SettingsScrollRegion> regions) {
        Set<String> activeIds = new HashSet<>();
        for (SettingsScrollRegion region : regions) {
            activeIds.add(region.id());
        }
        nestedScrollStates.keySet().removeIf(id -> !activeIds.contains(id));
    }

    private ModuleSettingsCategory selectedCategory() {
        return selectedModuleId == null ? null : registry.find(selectedModuleId);
    }

    /**
     * A kernel-only install has no module pages. Without a word here the screen is an empty frame with three
     * buttons, which reads as a broken page rather than "nothing is installed".
     */
    private void drawEmptyState(GuiGraphics guiGraphics, SettingsScreenLayout layout) {
        Component title = Component.translatable("tianshu.gui.settings.empty.title");
        int centreX = (layout.leftX() + layout.rightX() + layout.rightWidth()) / 2;
        int centreY = (layout.contentTop() + layout.actionsY()) / 2;
        guiGraphics.drawCenteredString(font, title, centreX, centreY - 4, 0xFFFFFFFF);
    }

    private Component statusMessage() {
        if (context instanceof TianshuSettingsContext settingsContext) {
            return UiTexts.toComponent(settingsContext.statusMessage());
        }
        return Component.empty();
    }

    /**
     * The player left the page: release the draft sessions here.
     *
     * <p>Leaving with unsaved drafts asks first, because the alternative is losing a session's worth of edits
     * to a stray Esc. The prompt is the vanilla {@link ConfirmScreen}; dismissing it (Esc there) returns here
     * rather than dropping the page along with its drafts.</p>
     */
    @Override
    public void onClose() {
        if (!coordinator().canSave()) {
            closeAndRelease();
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        minecraft.setScreen(new DiscardDraftConfirmScreen(
                discard -> {
                    if (discard) {
                        closeAndRelease();
                    } else {
                        minecraft.setScreen(this);
                    }
                },
                Component.translatable("tianshu.gui.settings.confirm.discard.title"),
                Component.translatable("tianshu.gui.settings.confirm.discard.message"),
                Component.translatable("tianshu.gui.settings.confirm.discard.leave"),
                Component.translatable("tianshu.gui.settings.confirm.discard.stay"),
                () -> minecraft.setScreen(this)
        ));
    }

    private void closeAndRelease() {
        context.settingsSessions().close();
        Minecraft.getInstance().setScreen(returnScreen);
    }

    /** A confirmation whose Esc means "go back to the page", not "dismiss the page with its drafts". */
    private static final class DiscardDraftConfirmScreen extends ConfirmScreen {
        private final Runnable onDismiss;

        private DiscardDraftConfirmScreen(
                it.unimi.dsi.fastutil.booleans.BooleanConsumer callback,
                Component title,
                Component message,
                Component leave,
                Component stay,
                Runnable onDismiss
        ) {
            super(callback, title, message, leave, stay);
            this.onDismiss = onDismiss;
        }

        @Override
        public void onClose() {
            onDismiss.run();
        }
    }

    @Override
    public boolean isPauseScreen() {
        return true;
    }

    private record VisibleRegion(int left, int top, int right, int bottom) {
        private boolean contains(double mouseX, double mouseY) {
            return mouseX >= left && mouseX <= right && mouseY >= top && mouseY <= bottom;
        }
    }

    private final class SelectionPanel<T> {
        private static final int ENTRY_HEIGHT = 18;
        private static final int PADDING = 6;
        private static final int MAX_VISIBLE = 10;
        private static final int WIDTH = 190;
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

        private SelectionPanel(UiText title, List<T> values, T selected, Function<T, UiText> labeler, Consumer<T> onSelect) {
            this.title = title == null ? UiText.literal("") : title;
            this.values = values == null ? List.of() : List.copyOf(values);
            this.selected = selected;
            this.labeler = labeler == null ? value -> UiText.literal(String.valueOf(value)) : labeler;
            this.onSelect = onSelect == null ? value -> {} : onSelect;
        }

        private void render(GuiGraphics guiGraphics, Font font, int screenWidth, int screenHeight, int mouseX, int mouseY) {
            int visibleCount = Math.min(MAX_VISIBLE, values.size());
            int titleHeight = font.lineHeight + PADDING * 2;
            int height = titleHeight + visibleCount * ENTRY_HEIGHT + PADDING;
            int x = (screenWidth - WIDTH) / 2;
            int y = (screenHeight - height) / 2;
            // The open dropdown is drawn above the page behind it because it starts its own stratum; 1.21.6 has no
            // depth buffer in the GUI pass, so a pushed pose could not have achieved that.
            guiGraphics.nextStratum();
            guiGraphics.fill(0, 0, screenWidth, screenHeight, 0x66000000);
            guiGraphics.fill(x, y, x + WIDTH, y + height, BACKGROUND);
            guiGraphics.renderOutline(x, y, WIDTH, height, BORDER);
            guiGraphics.drawCenteredString(font, UiTexts.toComponent(title), screenWidth / 2, y + PADDING, 0xFFFFFFFF);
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
        }

        private void mouseClicked(double mouseX, double mouseY) {
            Font font = Minecraft.getInstance().font;
            int visibleCount = Math.min(MAX_VISIBLE, values.size());
            int titleHeight = font.lineHeight + PADDING * 2;
            int height = titleHeight + visibleCount * ENTRY_HEIGHT + PADDING;
            int x = (TianshuSettingsScreen.this.width - WIDTH) / 2;
            int y = (TianshuSettingsScreen.this.height - height) / 2;
            int entryY = y + titleHeight;
            SettingsScrollbar bar = scrollbar(x, entryY, visibleCount);
            if (scrollbarDrag.press(bar, mouseX, mouseY, offset -> scrollOffset = offset)) return;
            if (mouseX >= x + 1 && mouseX < bar.contentRight() && mouseY >= entryY && mouseY < entryY + visibleCount * ENTRY_HEIGHT) {
                int idx = (int) ((mouseY - entryY) / ENTRY_HEIGHT) + scrollOffset;
                if (idx >= 0 && idx < values.size()) {
                    onSelect.accept(values.get(idx));
                }
                return;
            }
            if (mouseX < x || mouseX >= x + WIDTH || mouseY < y || mouseY >= y + height) {
                selectionPanel = null;
            }
        }

        private void mouseScrolled(double scrollY) {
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
}
