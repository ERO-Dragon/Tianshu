package com.rheinmetal.tianshu.mc.ui.settings;

import com.rheinmetal.tianshu.client.api.settings.layer.SettingsLayerElement;
import com.rheinmetal.tianshu.client.api.settings.layer.SettingsLayerModel;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * A modal panel over the settings page. NeoForge draws the page through its layer stack.
 * Fabric replaces the current screen, so the panel draws its parent as the background.
 */
public final class SettingsLayerScreen extends Screen {
    /** The page is on screen below; this only darkens it so the panel reads as the active surface. */
    private static final int DIM_COLOR = 0xA0101418;

    private final Screen parent;
    private final SettingsLayerModel layer;
    private VanillaSettingsLayerRenderer renderer;
    private SettingsSelectionPanel<String> selectionPanel;
    private final boolean drawParent;
    private boolean closed;

    /** The layer-stack form: the page below is drawn by the stack, so this screen does not paint it. */
    public SettingsLayerScreen(Screen parent, SettingsLayerModel layer) {
        this(parent, layer, false);
    }

    /**
     * @param drawParent whether the page below has to be drawn by this screen. False on a loader whose GUI layer
     *                   stack keeps the page alive underneath; true on one that replaces the current screen, where
     *                   nothing else would paint it.
     */
    public SettingsLayerScreen(Screen parent, SettingsLayerModel layer, boolean drawParent) {
        super(titleOf(layer));
        this.parent = parent;
        this.layer = Objects.requireNonNull(layer, "layer");
        this.drawParent = drawParent;
    }

    /** Lets the renderer hand its controls to this screen. */
    public void addLayerWidget(AbstractWidget widget) {
        addRenderableWidget(widget);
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

    /** The parent owns the panorama, blur and page decorations. Its controls stay outside pointer focus. */
    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        if (drawParent) {
            parent.renderWithTooltipAndSubtitles(graphics, Integer.MAX_VALUE, Integer.MAX_VALUE, partialTick);
            // The page also queues outlines for the renderer's final deferred pass. Flush those now, or they will
            // be emitted after this layer's panel by the outer screen render loop.
            graphics.renderDeferredElements();
        }
        // Start the overlay in a later stratum so the page's GUI states cannot be resolved above the dim and panel.
        graphics.nextStratum();
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        if (renderer.refresh()) {
            rebuildWidgets();
        }
        if (getFocused() instanceof AbstractWidget widget && !widget.visible) {
            setFocused(null);
            setDragging(false);
        }
        graphics.fill(0, 0, width, height, DIM_COLOR);
        int contentX = selectionPanel == null ? mouseX : Integer.MIN_VALUE;
        int contentY = selectionPanel == null ? mouseY : Integer.MIN_VALUE;
        renderer.render(graphics, font, layer, contentX, contentY);
        for (GuiEventListener child : children()) {
            renderer.renderWidget(graphics, child, contentX, contentY, partialTick);
        }
        if (selectionPanel != null) {
            // Resolve this layer's queued outlines before the nested picker starts its higher stratum.
            graphics.renderDeferredElements();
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
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        double mouseX = event.x();
        double mouseY = event.y();
        int button = event.button();
        if (selectionPanel != null) {
            if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
                selectionPanel.mouseClicked(font, width, height, mouseX, mouseY);
            }
            return true;
        }
        if (renderer.mouseClicked(mouseX, mouseY, button)) {
            return true;
        }
        if (super.mouseClicked(event, doubleClick)) {
            return true;
        }
        if (button == 0 && !renderer.contains(mouseX, mouseY)) {
            onClose();
        }
        return true;
    }

    /** Vanilla routes both clicks and wheel events through this hit test, including over fixed controls. */
    @Override
    public Optional<GuiEventListener> getChildAt(double mouseX, double mouseY) {
        if (selectionPanel != null) {
            return Optional.empty();
        }
        for (GuiEventListener child : children()) {
            if (child.isMouseOver(mouseX, mouseY) && renderer.acceptsPointer(child, mouseX, mouseY)) {
                return Optional.of(child);
            }
        }
        return Optional.empty();
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (selectionPanel != null) {
            selectionPanel.mouseScrolled(scrollY);
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY)
                || renderer.mouseScrolled(mouseX, mouseY, scrollY);
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dragX, double dragY) {
        return renderer.scrollbarDrag.drag(event.y(), event.button()) || selectionPanel != null
                || super.mouseDragged(event, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (renderer.scrollbarDrag.release(event.button()) || selectionPanel != null) {
            setDragging(false);
            return true;
        }
        return super.mouseReleased(event);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (selectionPanel != null) {
            if (event.key() == GLFW.GLFW_KEY_ESCAPE) {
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
            if (minecraft.screen == this) {
                if (drawParent) {
                    minecraft.setScreen(parent);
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
            finishLayer();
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
