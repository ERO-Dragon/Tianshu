package com.rheinmetal.tianshu.mc.ui.settings;

import com.rheinmetal.tianshu.client.api.settings.layer.SettingsLayerModel;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.Objects;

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
        renderer = new VanillaSettingsLayerRenderer(this::addLayerWidget, this::onClose);
        renderer.build(layer, font, width, height);
        if (renderer.initialFocus() != null) {
            setInitialFocus(renderer.initialFocus());
        }
    }

    /** The parent owns the panorama, blur and page decorations. Its controls stay outside pointer focus. */
    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        if (drawParent) {
            parent.extractRenderStateWithTooltipAndSubtitles(graphics, Integer.MAX_VALUE, Integer.MAX_VALUE, partialTick);
        }
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        renderer.refresh(layer);
        graphics.fill(0, 0, width, height, DIM_COLOR);
        renderer.render(graphics, font, layer, mouseX, mouseY);
        super.extractRenderState(graphics, mouseX, mouseY, partialTick);
    }

    @Override
    public boolean mouseClicked(net.minecraft.client.input.MouseButtonEvent event, boolean doubleClick) {
        double mouseX = event.x();
        double mouseY = event.y();
        int button = event.button();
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

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (renderer.mouseScrolled(mouseX, mouseY, scrollY)) {
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean mouseDragged(net.minecraft.client.input.MouseButtonEvent event, double dragX, double dragY) {
        return renderer.scrollbarDrag.drag(event.y(), event.button()) || super.mouseDragged(event, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(net.minecraft.client.input.MouseButtonEvent event) {
        return renderer.scrollbarDrag.release(event.button()) || super.mouseReleased(event);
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
