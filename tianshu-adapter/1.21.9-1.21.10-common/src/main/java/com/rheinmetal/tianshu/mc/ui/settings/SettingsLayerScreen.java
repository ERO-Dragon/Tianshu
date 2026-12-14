package com.rheinmetal.tianshu.mc.ui.settings;

import com.rheinmetal.tianshu.client.api.settings.layer.SettingsLayerModel;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Renderable;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;


import java.util.Objects;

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
            parent.resize(minecraft, width, height);
        }
        renderer = new VanillaSettingsLayerRenderer(this::addLayerWidget, this::onClose);
        renderer.build(layer, font, width, height);
        if (renderer.initialFocus() != null) {
            setInitialFocus(renderer.initialFocus());
        }
    }

    /**
     * Exactly one of the two screens may blur, and which one depends on who draws the page below.
     *
     * <p>1.21.10 records at most one blur per frame and throws "Can only blur once per frame" instead of blending
     * twice. That exception comes out of the render loop with no recovery: it takes the client down.</p>
     *
     * <p>Under a GUI layer stack the page below is rendered as a screen of its own, background included, so it
     * carries the blur and this screen must stay out of it. Where the page is drawn by this screen instead, the call
     * is a plain {@code render} that paints no background at all — so here this screen is the only one that can blur,
     * and it must.</p>
     */
    @Override
    protected void renderBlurredBackground(GuiGraphics graphics) {
        if (drawParent) {
            super.renderBlurredBackground(graphics);
        }
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {        renderer.refresh(layer);
        if (drawParent) {
            // No layer stack here: the page this screen replaced is not drawn by anyone else. 1.21.6 collects GUI
            // drawing into ordered render states instead of writing into the frame as it goes, so drawing the page
            // first and the panel after it is what puts the panel on top —there is no depth buffer to lean on.
            parent.render(graphics, Integer.MAX_VALUE, Integer.MAX_VALUE, partialTick);
        }
        // With a layer stack, the page below is already drawn at a lower depth; drawing it again here would
        // put its text above this panel, so this screen starts with the dim and the panel.
        graphics.fill(0, 0, width, height, DIM_COLOR);
        renderer.render(graphics, font, layer, mouseX, mouseY);
        for (GuiEventListener child : children()) {
            if (child instanceof Renderable renderable) {
                renderable.render(graphics, mouseX, mouseY, partialTick);
            }
        }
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
        double mouseX = event.x();
        double mouseY = event.y();
        int button = event.button();
        return renderer.scrollbarDrag.drag(mouseY, button) || super.mouseDragged(event, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(net.minecraft.client.input.MouseButtonEvent event) {
        double mouseX = event.x();
        double mouseY = event.y();
        int button = event.button();
        return renderer.scrollbarDrag.release(button) || super.mouseReleased(event);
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
