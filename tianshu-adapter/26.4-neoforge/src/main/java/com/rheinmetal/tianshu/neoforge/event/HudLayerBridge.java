package com.rheinmetal.tianshu.neoforge.event;

import java.util.function.Consumer;

import net.minecraft.client.gui.GuiGraphicsExtractor;

/**
 * Where the GUI-layer listener finds the shared renderer.
 *
 * <p>The layer is registered while the mod loads, but the renderer only exists once the client session is assembled,
 * so the two meet through this one field instead of the layer holding a half-built client.</p>
 */
public final class HudLayerBridge {

    /** The shared renderer, or null before the client bootstrapped. */
    public static volatile Consumer<GuiGraphicsExtractor> renderer;

    private HudLayerBridge() {
    }
}
