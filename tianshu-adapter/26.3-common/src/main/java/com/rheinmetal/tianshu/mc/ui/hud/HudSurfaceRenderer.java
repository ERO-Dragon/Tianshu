package com.rheinmetal.tianshu.mc.ui.hud;

import com.rheinmetal.tianshu.api.ModIdentity;
import com.rheinmetal.tianshu.api.client.host.hud.HudFrameContext;
import com.rheinmetal.tianshu.api.client.host.hud.HudProgram;
import com.rheinmetal.tianshu.api.client.host.hud.ScalableTextSurface;
import com.rheinmetal.tianshu.api.diagnostics.DiagnosticEvent;
import com.rheinmetal.tianshu.api.diagnostics.DiagnosticPrivacy;
import com.rheinmetal.tianshu.api.diagnostics.DiagnosticSeverity;
import com.rheinmetal.tianshu.api.diagnostics.DiagnosticSink;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** A frame-bound surface shared by the HUD and the layout editor. */
public final class HudSurfaceRenderer implements ScalableTextSurface {
    public static final String CODE_PROGRAM_UNAVAILABLE = "HUD_PROGRAM_UNAVAILABLE";

    private final DiagnosticSink diagnostics;
    private final HudDrawSlots shaderDraws = new HudDrawSlots();

    HudSurfaceRenderer(DiagnosticSink diagnostics) {
        this.diagnostics = diagnostics;
    }

    /**
     * Measured widths are keyed by the text itself, so a HUD layer that renders changing text (coordinates,
     * timers, counters) would otherwise grow this map for the whole session. The cap is far above what a
     * screenful of HUD text needs; eviction costs one re-measure, never a wrong width.
     */
    private static final int TEXT_WIDTH_CACHE_CAPACITY = 256;

    private final Map<String, Float> textWidths = new LinkedHashMap<>(TEXT_WIDTH_CACHE_CAPACITY, 0.75F, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Float> eldest) {
            return size() > TEXT_WIDTH_CACHE_CAPACITY;
        }
    };
    private final Map<String, Identifier> textures = new HashMap<>();
    private final Set<String> missingTextures = new HashSet<>();
    private final Set<String> unavailablePrograms = new HashSet<>();

    private GuiGraphicsExtractor graphics;
    private Font font;
    private double guiScale;
    private long textMetricsRevision;
    private HudFrameContext frame;

    void bind(GuiGraphicsExtractor graphics, Font font, HudFrameContext frame, double guiScale) {
        if (this.font != font || this.guiScale != guiScale) {
            invalidateTextMetrics();
        }
        if (this.graphics != graphics) {
            shaderDraws.beginFrame();
        }
        this.graphics = graphics;
        this.font = font;
        this.frame = frame;
        this.guiScale = guiScale;
    }

    /** Resource and language reloads change both caches' answers, so the platform clears them together. */
    void resetCaches() {
        invalidateTextMetrics();
        textures.clear();
        missingTextures.clear();
        unavailablePrograms.clear();
        shaderDraws.close();
        graphics = null;
        frame = null;
    }

    private void invalidateTextMetrics() {
        textWidths.clear();
        textMetricsRevision++;
    }

    @Override
    public long textMetricsRevision() {
        return textMetricsRevision;
    }

    @Override
    public int width() {
        return frame == null ? 1 : frame.width();
    }

    @Override
    public int height() {
        return frame == null ? 1 : frame.height();
    }

    @Override
    public int textWidth(String text) {
        return (int) Math.ceil(measuredWidth(text));
    }

    @Override
    public float textWidth(String text, float scale) {
        return measuredWidth(text) * ScalableTextSurface.effectiveScale(scale);
    }

    private float measuredWidth(String text) {
        if (text == null || text.isEmpty() || font == null) {
            return 0;
        }
        Float cached = textWidths.get(text);
        if (cached != null) {
            return cached;
        }
        float width = font.getSplitter().stringWidth(text);
        textWidths.put(text, width);
        return width;
    }

    @Override
    public int lineHeight() {
        return font == null ? 9 : font.lineHeight;
    }

    @Override
    public void fill(float left, float top, float right, float bottom, int argb) {
        if (graphics == null) {
            return;
        }
        // A solid rectangle has no texture: 1.21.6 names the pipeline explicitly, and the textured one would sample
        // a sampler nothing bound.
        graphics.fill(
                Math.round(left),
                Math.round(top),
                Math.round(right),
                Math.round(bottom),
                argb
        );
    }

    @Override
    public void text(String text, float x, float y, int argb, boolean shadow) {
        text(text, x, y, argb, shadow, 1.0F);
    }

    @Override
    public void text(String text, float x, float y, int argb, boolean shadow, float scale) {
        if (graphics == null || font == null || text == null || text.isBlank()) {
            return;
        }
        float factor = ScalableTextSurface.effectiveScale(scale);
        if (factor == 1.0F) {
            graphics.text(font, text, Math.round(x), Math.round(y), argb, shadow);
            return;
        }
        var pose = graphics.pose();
        pose.pushMatrix();
        try {
            pose.translate(x, y);
            pose.scale(factor, factor);
            graphics.text(font, text, 0, 0, argb, shadow);
        } finally {
            pose.popMatrix();
        }
    }

    @Override
    public void blit(
            String textureId,
            float centreX,
            float centreY,
            float width,
            float height,
            float rotationRadians,
            float scale,
            float alpha
    ) {
        if (graphics == null || alpha <= 0.01F) {
            return;
        }
        Identifier location = resolve(textureId);
        if (location == null) {
            return;
        }
        int drawWidth = Math.max(1, Math.round(width));
        int drawHeight = Math.max(1, Math.round(height));
        graphics.pose().pushMatrix();
        try {
            graphics.pose().translate(centreX, centreY);
            graphics.pose().rotate(rotationRadians);
            graphics.pose().scale(Math.max(0.01F, scale), Math.max(0.01F, scale));
            // Keep half-pixels in the pose: blit's integer origin would shift an odd-sized quad off its pivot.
            graphics.pose().translate(-0.5F * drawWidth, -0.5F * drawHeight);
            // 1.21.6 carries the layer's opacity in the blit colour: there is no shader colour left to set, and the
            // blend and depth state the overlay used to toggle now belongs to the pipeline.
            graphics.blit(
                    RenderPipelines.GUI_TEXTURED,
                    location,
                    0,
                    0,
                    0.0F,
                    0.0F,
                    drawWidth,
                    drawHeight,
                    drawWidth,
                    drawHeight,
                    opacity(Math.min(1.0F, alpha))
            );
        } catch (RuntimeException missing) {
            missingTextures.add(textureId);
        } finally {
            graphics.pose().popMatrix();
        }
    }

    /** An opaque tint carrying one opacity byte, the form a blit colour takes. */
    private static int opacity(float alpha) {
        int channel = Math.max(0, Math.min(255, Math.round(alpha * 255.0F)));
        return channel << 24 | 0x00FFFFFF;
    }

    @Override
    public <P> void shaderRect(
            HudProgram<P> program,
            float left,
            float top,
            float right,
            float bottom,
            P params
    ) {
        if (graphics == null || program == null || params == null) {
            return;
        }
        String declaration = HudShaderPrograms.declaration(program.id());
        if (declaration == null) {
            if (unavailablePrograms.add("undeclared:" + program.id())) {
                reportUnavailable(program, null);
            }
            return;
        }
        if (unavailablePrograms.contains(declaration)) {
            return;
        }
        // The square is allocated in whole GUI pixels and then scaled by the display scale, so its aspect matches the
        // blit rect exactly; drawing it at round(width * guiScale) leaves the two disagreeing whenever that product
        // is not a multiple of the scale and the image arrives very slightly stretched.
        int squareWidth = Math.max(1, Math.round(right - left));
        int squareHeight = Math.max(1, Math.round(bottom - top));
        int scale = Math.max(1, (int) Math.round(guiScale));
        int pixelsWide = squareWidth * scale;
        int pixelsHigh = squareHeight * scale;
        try {
            HudShaderPrograms.Program built = HudShaderPrograms.program(program.id(), declaration);
            if (built == null) {
                // Nothing is drawable for this program yet. That is the ordinary state of its first frames — the
                // device is still compiling it — so the frame is simply left without that layer rather than
                // stalled. Only a compile that has actually answered "no" is worth reporting.
                String failure = HudShaderPrograms.failure(program.id());
                if (failure != null && unavailablePrograms.add(declaration)) {
                    reportUnavailableWithReason(program, failure);
                }
                return;
            }
            built.uniforms().reset(frame == null ? 0.0F : frame.renderMillis() / 1000.0F);
            program.bind(built.uniforms(), params);
            HudDrawSlots.Drawn drawn = shaderDraws.draw(built, pixelsWide, pixelsHigh);
            // blit only accepts whole pixels, so it draws the square at one GUI pixel per source pixel and the pose
            // carries the shrink: rounding the rect every frame is what makes a shrinking icon step.
            int baseWidth = Math.max(1, Math.round(drawn.width() / (float) scale));
            int baseHeight = Math.max(1, Math.round(drawn.height() / (float) scale));
            graphics.pose().pushMatrix();
            try {
                graphics.pose().translate(left, top);
                graphics.pose().scale((right - left) / baseWidth, (bottom - top) / baseHeight);
                graphics.blit(built.composite(), drawn.texture(), 0, 0, 0.0F, 0.0F,
                        baseWidth, baseHeight,
                        drawn.width(), drawn.height(), drawn.width(), drawn.height());
            } finally {
                graphics.pose().popMatrix();
            }
        } catch (RuntimeException failure) {
            if (unavailablePrograms.add(declaration)) {
                reportUnavailable(program, failure);
            }
        }
    }

    private void reportUnavailable(HudProgram<?> program, Exception failure) {
        Map<String, String> attributes = new LinkedHashMap<>();
        attributes.put("program", String.valueOf(program.id()));
        if (failure != null) {
            attributes.put("error", failure.getClass().getSimpleName());
        }
        diagnostics.publish(DiagnosticEvent.now(
                ModIdentity.MOD_ID,
                CODE_PROGRAM_UNAVAILABLE,
                DiagnosticSeverity.WARN,
                DiagnosticPrivacy.PUBLIC,
                attributes));
    }

    private void reportUnavailableWithReason(HudProgram<?> program, String reason) {
        Map<String, String> attributes = new LinkedHashMap<>();
        attributes.put("program", String.valueOf(program.id()));
        attributes.put("reason", reason);
        diagnostics.publish(DiagnosticEvent.now(
                ModIdentity.MOD_ID,
                CODE_PROGRAM_UNAVAILABLE,
                DiagnosticSeverity.WARN,
                DiagnosticPrivacy.PUBLIC,
                attributes));
    }

    private Identifier resolve(String textureId) {
        if (textureId == null || textureId.isBlank() || missingTextures.contains(textureId)) {
            return null;
        }
        Identifier cached = textures.get(textureId);
        if (cached != null) {
            return cached;
        }
        Identifier location = Identifier.tryParse(textureId);
        if (location == null) {
            missingTextures.add(textureId);
            return null;
        }
        try {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft == null
                    || minecraft.getResourceManager() == null
                    || minecraft.getResourceManager().getResource(location).isEmpty()) {
                missingTextures.add(textureId);
                return null;
            }
        } catch (RuntimeException unavailable) {
            missingTextures.add(textureId);
            return null;
        }
        textures.put(textureId, location);
        return location;
    }
}
