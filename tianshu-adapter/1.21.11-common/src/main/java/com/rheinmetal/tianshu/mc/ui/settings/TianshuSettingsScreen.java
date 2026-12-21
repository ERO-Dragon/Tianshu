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
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

import java.util.List;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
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
    private final Map<SettingsScrollRegion, SettingsPanelClip> visibleRegionCache = new java.util.IdentityHashMap<>();
    /** Top-level module controls are input children rendered under the main panel viewport clip. */
    private final Set<AbstractWidget> panelWidgets = new LinkedHashSet<>();
    private SettingsPanelClip panelViewport;
    private Button saveButton;
    private final List<Runnable> actionStateUpdates = new ArrayList<>();
    private SettingsSelectionPanel<?> selectionPanel;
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
            panelViewport = SettingsPanelClip.panel(cachedLayout);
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
        panelWidgets.clear();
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
        SettingsRenderResult result = renderer.render(this, font, contentX, layout.viewportTop() + 4,
                Math.max(1, panelViewport.contentRight() - contentX), viewport, panel.templates());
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

    @Override
    public void addSettingsWidget(AbstractWidget widget) {
        panelWidgets.add(widget);
        // Keep normal screen input dispatch while giving the scrolling panel its own clipped render pass.
        addWidget(widget);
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
        selectionPanel = new SettingsSelectionPanel<>(title, values, selected, labeler, value -> {
            if (onSelect != null) {
                onSelect.accept(value);
            }
            rebuildCurrentPage();
        }, () -> selectionPanel = null, scrollbarDrag);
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
        int delta = -(int) Math.signum(scrollY) * SCROLL_STEP;
        for (SettingsScrollRegion region : rightPanelScrollRegions) {
            SettingsPanelClip visible = visibleRegion(region);
            if (visible != null && visible.contains(mouseX, mouseY) && region.canScroll()) {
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
        if (panelViewport.contains(mouseX, mouseY) && rightPanelScroll.canScroll()) {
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
        drawPanelDecorations(guiGraphics, true);
    }

    @Override
    public void render(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        int contentMouseX = selectionPanel == null ? mouseX : Integer.MIN_VALUE;
        int contentMouseY = selectionPanel == null ? mouseY : Integer.MIN_VALUE;
        clearPointerFocus(contentMouseX, contentMouseY);
        updateActionStates();
        super.render(guiGraphics, contentMouseX, contentMouseY, partialTick);
        SettingsScreenLayout layout = pageLayout();
        panelViewport.renderWidgets(guiGraphics, panelWidgets, contentMouseX, contentMouseY, partialTick);
        for (SettingsScrollRegion region : rightPanelScrollRegions) {
            SettingsPanelClip visible = visibleRegion(region);
            if (visible != null) {
                visible.renderWidgets(guiGraphics, region.widgets(), contentMouseX, contentMouseY, partialTick);
            }
        }
        drawPanelDecorations(guiGraphics, false);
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
            if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
                selectionPanel.mouseClicked(font, width, height, mouseX, mouseY);
            }
            return true;
        }
        SettingsScreenLayout layout = pageLayout();
        if (button == 0 && scrollbarDrag.press(chrome.scrollbar(layout, rightPanelScroll), mouseX, mouseY, offset -> {
            rightPanelScroll = rightPanelScroll.withOffset(offset);
            requestRebuildCurrentPage();
        })) return true;
        for (SettingsScrollRegion region : rightPanelScrollRegions) {
            SettingsPanelClip visible = visibleRegion(region);
            if (visible == null || !visible.contains(mouseX, mouseY)) {
                continue;
            }
            if (button == 0 && region.canScroll() && scrollbarDrag.press(regionScrollbar(region, visible),
                    mouseX, mouseY, offset -> {
                        nestedScrollStates.computeIfPresent(region.id(), (id, state) -> state.withOffset(offset));
                        requestRebuildCurrentPage();
                    })) return true;
            if (!visible.containsContent(mouseX, mouseY)) return true;
            for (AbstractWidget widget : region.widgets()) {
                if (widget.mouseClicked(event, doubleClick)) {
                    return true;
                }
            }
            return true;
        }
        return super.mouseClicked(event, doubleClick);
    }

    /** Vanilla resolves clicks and scrolls here. A clipped row must never intercept the fixed controls. */
    @Override
    public Optional<GuiEventListener> getChildAt(double mouseX, double mouseY) {
        if (panelWidgets.isEmpty() || panelViewport.containsContent(mouseX, mouseY)) {
            return super.getChildAt(mouseX, mouseY);
        }
        for (GuiEventListener child : children()) {
            if (!panelWidgets.contains(child) && child.isMouseOver(mouseX, mouseY)) {
                return Optional.of(child);
            }
        }
        return Optional.empty();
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
        boolean pointerInPanel = panelViewport.containsContent(mouseX, mouseY);
        for (var child : children()) {
            if (child instanceof AbstractWidget widget && !(widget instanceof EditBox) && widget.isFocused()
                    && ((!pointerInPanel && panelWidgets.contains(widget)) || !widget.isMouseOver(mouseX, mouseY))) {
                widget.setFocused(false);
            }
        }
    }

    private void drawPanelDecorations(GuiGraphics graphics, boolean background) {
        panelViewport.drawDecorations(graphics, rightPanelDecorations, background);
        for (SettingsScrollRegion region : rightPanelScrollRegions) {
            SettingsPanelClip visible = visibleRegion(region);
            if (visible == null) continue;
            visible.drawDecorations(graphics, region.decorations(), background);
            if (!background && region.canScroll()) regionScrollbar(region, visible).draw(graphics);
        }
    }

    private SettingsScrollbar regionScrollbar(SettingsScrollRegion region, SettingsPanelClip visible) {
        ScrollState scroll = nestedScrollStates.get(region.id());
        return new SettingsScrollbar(visible.right(), visible.top(), visible.bottom() - visible.top(), scroll);
    }

    /**
     * The on-screen clip of one scroll region, memoised for the frame.
     *
     * <p>The same region is clipped three times per frame (background, border, widgets) and used again for hit
     * testing; the cache is keyed to the region instance and dropped whenever the layout or the regions change.</p>
     */
    private SettingsPanelClip visibleRegion(SettingsScrollRegion region) {
        SettingsPanelClip cached = visibleRegionCache.get(region);
        if (cached != null) {
            return cached;
        }
        SettingsPanelClip computed = panelViewport.intersect(region.x(), region.y(), region.width(), region.height());
        if (computed != null) visibleRegionCache.put(region, computed);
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

}
