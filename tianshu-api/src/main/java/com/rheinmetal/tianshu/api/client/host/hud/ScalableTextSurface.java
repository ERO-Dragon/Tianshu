package com.rheinmetal.tianshu.api.client.host.hud;

/**
 * A HUD surface that measures and draws the current font at a caller-selected scale.
 * Layers can discover the complete capability with {@code surface instanceof ScalableTextSurface}.
 * Positions and measurements are in GUI logical pixels. A scale of one uses the native font size.
 * A non-positive or non-finite scale uses the native size for both layout and drawing.
 */
public interface ScalableTextSurface extends HudSurface {
    /** Scaled layout width, excluding the optional shadow. Keep the fractional result when wrapping. */
    float textWidth(String text, float scale);

    /** Distance in logical pixels between consecutive line origins. */
    default float lineHeight(float scale) {
        return lineHeight() * effectiveScale(scale);
    }

    /** Draws one line at the given GUI position. Only its size is scaled. */
    void text(String text, float x, float y, int argb, boolean shadow, float scale);

    /** Changes when resource reload, font replacement or GUI scale invalidates cached text layouts. */
    long textMetricsRevision();

    /** Use the same factor for the render transform and both measurements. */
    static float effectiveScale(float scale) {
        return Float.isFinite(scale) && scale > 0.0F ? scale : 1.0F;
    }
}
