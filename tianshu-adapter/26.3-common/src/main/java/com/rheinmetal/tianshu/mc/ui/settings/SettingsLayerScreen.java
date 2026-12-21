package com.rheinmetal.tianshu.mc.ui.settings;

import com.rheinmetal.tianshu.client.api.settings.layer.SettingsLayerElement;
import com.rheinmetal.tianshu.client.api.settings.layer.SettingsLayerModel;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.systems.RenderSystem;
import com.rheinmetal.tianshu.mc.ui.FileBrowserScreen;
import com.rheinmetal.tianshu.mc.ui.UiMouse;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * The window that shows one {@link SettingsLayerModel} over the settings page.
 *
 * <p>It is pushed onto NeoForge's GUI layer stack, which keeps the page below alive: that page is never
 * removed, keeps its widgets and its unsaved state, and is drawn by the stack itself. This screen
 * therefore draws only what belongs on top of it —a dim layer and the panel —and never the page again.
 * That is not a style choice: the stack renders the page first and this screen second, so drawing the
 * page here would paint its text above the panel.
 *
 * <p>Leaving is one path: {@link #onClose()} runs the layer's close hook, pops this layer off the stack
 * and asks the page underneath to rebuild, so a confirmed change becomes visible immediately. {@code Esc},
 * a closing button and the window being replaced all end here, and the close hook runs exactly once.
 */
public final class SettingsLayerScreen extends Screen {
    /** The page is on screen below; this only darkens it so the panel reads as the active surface. */
    private static final int DIM_COLOR = 0xA0101418;

    private final Screen parent;
    private final SettingsLayerModel layer;
    private VanillaSettingsLayerRenderer renderer;
    private SettingsSelectionPanel<String> selectionPanel;
    /** Pushes a child screen on the loader's own stack; null when this screen replaces the page instead. */
    private final Consumer<Screen> pushLayer;
    private final boolean drawParent;
    private boolean openingChild;
    private boolean closed;

    /** The layer-stack form: the page below is drawn by the stack, so this screen does not paint it. */
    public SettingsLayerScreen(Screen parent, SettingsLayerModel layer) {
        this(parent, layer, (Consumer<Screen>) null, false);
    }

    /** The layer-stack form with the loader's push callback, so a child screen joins the same stack. */
    public SettingsLayerScreen(Screen parent, SettingsLayerModel layer, Consumer<Screen> pushLayer) {
        this(parent, layer, pushLayer, pushLayer == null);
    }

    /**
     * @param drawParent whether the page below has to be drawn by this screen. False on a loader whose GUI layer
     *                   stack keeps the page alive underneath; true on one that replaces the current screen, where
     *                   nothing else would paint it.
     */
    public SettingsLayerScreen(Screen parent, SettingsLayerModel layer, boolean drawParent) {
        this(parent, layer, (Consumer<Screen>) null, drawParent);
    }

    private SettingsLayerScreen(Screen parent, SettingsLayerModel layer, Consumer<Screen> pushLayer, boolean drawParent) {
        super(titleOf(layer));
        this.parent = parent;
        this.layer = Objects.requireNonNull(layer, "layer");
        this.pushLayer = pushLayer;
        this.drawParent = drawParent;
    }

    /** Opens the game's file browser without losing the layer's close hook to the transition. */
    public void openFileBrowser(FileBrowserScreen browser) {
        if (pushLayer != null) {
            // The loader's screen stack must own the browser too: setScreen would clear the whole stack.
            browser.openOnStack(pushLayer);
            return;
        }
        // setScreen calls removed() synchronously. The browser now owns the close hook until it returns.
        openingChild = true;
        try {
            browser.openReplacing(this::finishLayer);
        } finally {
            openingChild = false;
        }
    }

    /** Lets the renderer hand its controls to this screen. */
    public void addLayerWidget(AbstractWidget widget) {
        // A form control is drawn by this screen inside the form viewport's scissor, so it is a plain child; every
        // other control is drawn by the screen's own render pass.
        if (renderer != null && renderer.isFormWidget(widget)) {
            addWidget(widget);
        } else {
            addRenderableWidget(widget);
        }
    }

    @Override
    protected void init() {
        if (drawParent && (parent.width != width || parent.height != height)) {
            parent.resize(width, height);
        }
        setDragging(false);
        selectionPanel = null;
        renderer = new VanillaSettingsLayerRenderer(this::addLayerWidget, this::onClose, this::openSelectionPanel);
        renderer.build(layer, font, width, height);
        if (renderer.initialFocus() != null) {
            setInitialFocus(renderer.initialFocus());
        }
    }

    /**
     * The page below owns the panorama, blur and menu background. On a loader whose GUI stack keeps the page alive,
     * the stack draws it; on one that replaces the current screen, nothing else would, so this phase draws it. 26.1
     * records blur as a deferred render state, so leaving it entirely to the parent is safe: the layer adds no second
     * blur request.
     */
    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        if (drawParent) {
            // No layer stack here: the page this screen replaced is not drawn by anyone else. 26.1 collects GUI
            // drawing into ordered render states instead of writing into the frame as it goes, so drawing the page
            // first and the panel after it is what puts the panel on top —there is no depth buffer to lean on.
            parent.extractRenderStateWithTooltipAndSubtitles(graphics, Integer.MAX_VALUE, Integer.MAX_VALUE,
                    partialTick);
            // The page also queues outlines for the renderer's final deferred pass. Flush those now, or they will
            // be emitted after this layer's panel by the outer screen extract loop.
            graphics.extractDeferredElements(mouseX, mouseY, partialTick);
        }
        // Start the overlay in a later stratum so the page's GUI states cannot be resolved above the dim and panel.
        graphics.nextStratum();
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        if (renderer.refresh()) {
            rebuildWidgets();
        }
        if (getFocused() instanceof AbstractWidget widget && !widget.visible) {
            setFocused(null);
            setDragging(false);
        }
        // With a layer stack, the page below is already drawn at a lower depth; drawing it again here would
        // put its text above this panel, so this screen starts with the dim and the panel.
        graphics.fill(0, 0, width, height, DIM_COLOR);
        int contentX = selectionPanel == null ? mouseX : Integer.MIN_VALUE;
        int contentY = selectionPanel == null ? mouseY : Integer.MIN_VALUE;
        renderer.render(graphics, font, layer, contentX, contentY);
        for (GuiEventListener child : children()) {
            if (renderer.isFormWidget(child)) {
                renderer.extractWidgetState(graphics, child, contentX, contentY, partialTick);
            }
        }
        super.extractRenderState(graphics, contentX, contentY, partialTick);
        if (selectionPanel != null) {
            // Resolve this layer's queued outlines before the nested picker starts its higher stratum.
            graphics.extractDeferredElements(mouseX, mouseY, partialTick);
            selectionPanel.render(graphics, font, width, height, mouseX, mouseY);
        }
    }

    private void openSelectionPanel(SettingsLayerElement.Select select) {
        List<String> options = select.availableOptions();
        if (!options.isEmpty()) {
            selectionPanel = new SettingsSelectionPanel<>(select.label(), options, select.currentValue(),
                    select.labeler(), selected -> {
                        if (select.availableOptions().contains(selected)) {
                            select.setter().accept(selected);
                        }
                    }, () -> selectionPanel = null, renderer.scrollbarDrag);
        }
    }

    @Override
    public boolean mouseClicked(net.minecraft.client.input.MouseButtonEvent event, boolean doubleClick) {
        double mouseX = event.x();
        double mouseY = event.y();
        int button = event.button();
        if (selectionPanel != null) {
            if (UiMouse.isLeft(button)) {
                selectionPanel.mouseClicked(font, width, height, mouseX, mouseY);
            }
            return true;
        }
        if (renderer.mouseClicked(mouseX, mouseY, button)) {
            return true;
        }
        if (dispatchWidgetClick(event, doubleClick, mouseX, mouseY)) {
            return true;
        }
        if (UiMouse.isLeft(button) && !renderer.contains(mouseX, mouseY)) {
            onClose();
        }
        return true;
    }

    private boolean dispatchWidgetClick(net.minecraft.client.input.MouseButtonEvent event, boolean doubleClick,
                                        double mouseX, double mouseY) {
        if (renderer.formViewportContains(mouseX, mouseY)) {
            return super.mouseClicked(event, doubleClick);
        }
        List<AbstractWidget> formWidgets = new ArrayList<>();
        List<Boolean> visibility = new ArrayList<>();
        for (GuiEventListener child : children()) {
            if (child instanceof AbstractWidget widget && renderer.isFormWidget(widget)) {
                formWidgets.add(widget);
                visibility.add(widget.visible);
                widget.visible = false;
            }
        }
        try {
            return super.mouseClicked(event, doubleClick);
        } finally {
            for (int index = 0; index < formWidgets.size(); index++) {
                formWidgets.get(index).visible = visibility.get(index);
            }
        }
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (selectionPanel != null) {
            selectionPanel.mouseScrolled(font, width, height, scrollY);
            return true;
        }
        if (renderer.mouseScrolled(mouseX, mouseY, scrollX, scrollY)) {
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean mouseDragged(net.minecraft.client.input.MouseButtonEvent event, double dragX, double dragY) {
        double mouseY = event.y();
        int button = event.button();
        return renderer.scrollbarDrag.drag(mouseY, button) || selectionPanel != null
                || super.mouseDragged(event, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(net.minecraft.client.input.MouseButtonEvent event) {
        int button = event.button();
        if (renderer.scrollbarDrag.release(button) || selectionPanel != null) {
            setDragging(false);
            return true;
        }
        return super.mouseReleased(event);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (selectionPanel != null) {
            if (event.key() == InputConstants.KEY_ESCAPE) {
                selectionPanel = null;
            }
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public boolean charTyped(CharacterEvent event) {
        return selectionPanel != null || super.charTyped(event);
    }

    @Override
    public void onClose() {
        if (closed) return;
        try {
            finishLayer();
        } finally {
            if (minecraft.gui.screen() == this) {
                if (drawParent) {
                    minecraft.gui.setScreen(parent);
                } else {
                    super.onClose();
                    if (parent instanceof TianshuSettingsScreen settingsScreen) {
                        settingsScreen.requestRebuildCurrentPage();
                    }
                }
            }
        }
    }

    @Override
    public void removed() {
        try {
            if (!openingChild) {
                finishLayer();
            }
        } finally {
            super.removed();
        }
    }

    /** Runs the description's close hook once, whichever way the window goes away. */
    private void finishLayer() {
        if (closed) {
            return;
        }
        closed = true;
        layer.onClosed().run();
    }

    private static Component titleOf(SettingsLayerModel layer) {
        return UiTexts.toComponent(Objects.requireNonNull(layer, "layer").title());
    }
}
