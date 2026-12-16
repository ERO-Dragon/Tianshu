package com.rheinmetal.tianshu.mc.ui.settings;

import com.rheinmetal.tianshu.mc.ui.UiMouse;

import com.rheinmetal.tianshu.client.api.settings.layer.SettingsLayerModel;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;

import java.util.Objects;

/** A modal screen that draws and restores the same settings page, including its unsaved drafts. */
public final class SettingsLayerScreen extends Screen {
    private static final int DIM_COLOR = 0xA0101418;

    private final TianshuSettingsScreen parent;
    private final SettingsLayerModel layer;
    private VanillaSettingsLayerRenderer renderer;
    private boolean closed;

    private SettingsLayerScreen(TianshuSettingsScreen parent, SettingsLayerModel layer) {
        super(UiTexts.toComponent(layer.title()));
        this.parent = parent;
        this.layer = layer;
    }

    public static void open(SettingsLayerModel layer) {
        Objects.requireNonNull(layer, "layer");
        Minecraft client = Minecraft.getInstance();
        client.execute(() -> {
            if (!(client.gui.screen() instanceof TianshuSettingsScreen parent)) {
                layer.onClosed().run();
                return;
            }
            SettingsLayerScreen modal = new SettingsLayerScreen(parent, layer);
            client.gui.setScreen(modal);
            // A screen-opening listener can cancel or redirect the transition before removed() can run.
            if (client.gui.screen() != modal) {
                modal.finishLayer();
            }
        });
    }

    @Override
    protected void init() {
        if (parent.width != width || parent.height != height) {
            parent.resize(width, height);
        }
        renderer = new VanillaSettingsLayerRenderer(this::addRenderableWidget, this::onClose);
        renderer.build(layer, font, width, height);
        if (renderer.initialFocus() != null) {
            setInitialFocus(renderer.initialFocus());
        }
    }

    /** The parent owns the panorama, blur and page decorations. Its controls stay outside pointer focus. */
    @Override
    public void extractBackground(GuiGraphicsExtractor graphics) {
        // 26.4 has no coordinates to pass: the parent reads the mouse from the extractor, so "the pointer is somewhere
        // else" is now said by drawing it without a mouse at all.
        graphics.extractWithoutMouse(() -> parent.extractRenderStateWithTooltipAndSubtitles(graphics));
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        renderer.refresh(layer);
        graphics.fill(0, 0, width, height, DIM_COLOR);
        renderer.render(graphics, font, layer, graphics.mouseX(), graphics.mouseY());
        super.extractRenderState(graphics);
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
        if (UiMouse.isLeft(button) && !renderer.contains(mouseX, mouseY)) {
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
        try {
            finishLayer();
        } finally {
            // Respect a new screen selected by the close hook. A cancelled return can be retried.
            if (minecraft.gui.screen() == this) {
                minecraft.gui.setScreen(parent);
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
}
