package com.rheinmetal.tianshu.mc.ui.hud;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.math.Axis;
import com.rheinmetal.tianshu.api.client.host.hud.HudFrameContext;
import com.rheinmetal.tianshu.api.client.host.hud.HudProgram;
import com.rheinmetal.tianshu.api.client.host.hud.HudSurface;
import com.rheinmetal.tianshu.api.client.host.hud.ScalableTextSurface;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.CompiledShaderProgram;
import net.minecraft.client.renderer.ShaderProgram;
import net.minecraft.resources.ResourceLocation;

import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * The one implementation of {@link HudSurface}: it turns the feature's drawing calls into Minecraft drawing.
 *
 * <p>Every piece of render state the platform owns lives here and nowhere else — the depth test, the shader colour,
 * the pose stack and the shader program. A feature call can therefore never leave the GUI in a broken
 * state, and a program that fails at runtime is remembered once instead of being retried every frame.</p>
 *
 * <p>The instance is bound to one frame at a time and reused; nothing here may be retained by a caller. Text widths and
 * texture lookups are cached because both are per-frame questions with stable answers.</p>
 */
public final class HudSurfaceRenderer implements ScalableTextSurface {
    /** Stable code: a feature declared a HUD program this Minecraft line cannot find. */
    public static final String CODE_PROGRAM_UNAVAILABLE = "HUD_PROGRAM_UNAVAILABLE";

    private static volatile com.rheinmetal.tianshu.api.diagnostics.DiagnosticSink diagnostics =
            com.rheinmetal.tianshu.api.diagnostics.DiagnosticSink.NOOP;

    /** Bound at client start, like every other platform sink: the shared layer logs nothing on its own. */
    public static void bindDiagnostics(com.rheinmetal.tianshu.api.diagnostics.DiagnosticSink sink) {
        diagnostics = sink == null ? com.rheinmetal.tianshu.api.diagnostics.DiagnosticSink.NOOP : sink;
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
    private final Map<String, ResourceLocation> textures = new HashMap<>();
    private final Set<String> missingTextures = new java.util.HashSet<>();
    private final Set<ShaderProgram> unavailablePrograms =
            Collections.newSetFromMap(new IdentityHashMap<>());
    private final ShaderUniformSink uniforms = new ShaderUniformSink();

    private GuiGraphics graphics;
    private Font font;
    private double guiScale;
    private long textMetricsRevision;
    private HudFrameContext frame;

    void bind(GuiGraphics graphics, Font font, HudFrameContext frame, double guiScale) {
        if (this.font != font || this.guiScale != guiScale) {
            invalidateTextMetrics();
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
        graphics.fill(
                RenderType.guiOverlay(),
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
            graphics.drawString(font, text, Math.round(x), Math.round(y), argb, shadow);
            return;
        }
        var pose = graphics.pose();
        pose.pushPose();
        try {
            pose.translate(x, y, 0.0F);
            pose.scale(factor, factor, 1.0F);
            graphics.drawString(font, text, 0, 0, argb, shadow);
        } finally {
            pose.popPose();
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
        ResourceLocation location = resolve(textureId);
        if (location == null) {
            return;
        }
        int drawWidth = Math.max(1, Math.round(width));
        int drawHeight = Math.max(1, Math.round(height));
        graphics.pose().pushPose();
        try {
            graphics.pose().translate(centreX, centreY, 0.0F);
            graphics.pose().mulPose(Axis.ZP.rotation(rotationRadians));
            graphics.pose().scale(Math.max(0.01F, scale), Math.max(0.01F, scale), 1.0F);
            // Keep half-pixels in the pose: blit's integer origin would shift an odd-sized quad off its pivot.
            graphics.pose().translate(-0.5F * drawWidth, -0.5F * drawHeight, 0.0F);
            beginOverlay(Math.min(1.0F, alpha));
            // 1.21.2 asks which render type the quad belongs to instead of inferring it from the texture.
            graphics.blit(
                    RenderType::guiTextured,
                    location,
                    0,
                    0,
                    0.0F,
                    0.0F,
                    drawWidth,
                    drawHeight,
                    drawWidth,
                    drawHeight
            );
        } catch (RuntimeException missing) {
            missingTextures.add(textureId);
        } finally {
            endOverlay();
            graphics.pose().popPose();
        }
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
        if (program == null || params == null) {
            return;
        }
        ShaderProgram declaration = HudShaderPrograms.get(program.id());
        if (declaration == null || unavailablePrograms.contains(declaration)) {
            return;
        }
        // Binding compiles and selects the program in 1.21.2. Compilation failures are reported by Minecraft and
        // produce a null result. Other failures, such as calling from the wrong thread, must keep their normal behavior.
        CompiledShaderProgram shader = RenderSystem.setShader(declaration);
        if (shader == null) {
            unavailablePrograms.add(declaration);
            reportUnavailable(program, null);
            return;
        }
        try {
            float time = (frame == null ? 0L : frame.renderMillis()) / 1_000.0F;
            uniforms.begin(shader, time);
            program.bind(uniforms, params);

            BufferBuilder buffer = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX);
            buffer.addVertex(left, bottom, 0.0F).setUv(0.0F, 1.0F);
            buffer.addVertex(right, bottom, 0.0F).setUv(1.0F, 1.0F);
            buffer.addVertex(right, top, 0.0F).setUv(1.0F, 0.0F);
            buffer.addVertex(left, top, 0.0F).setUv(0.0F, 0.0F);
            MeshData mesh = buffer.build();
            if (mesh == null) {
                return;
            }
            beginOverlay(1.0F);
            try {
                    BufferUploader.drawWithShader(mesh);
            } finally {
                endOverlay();
            }
        } catch (RuntimeException failure) {
            // One bad program must not cost a frame every tick: remember it and skip that program for the rest of the session.
            unavailablePrograms.add(declaration);
            reportUnavailable(program, failure);
        }
    }

    /**
     * Says once that this session cannot draw a program.
     *
     * <p>A missing or failed program is recorded before this method is called, so each program reports at most once until
     * resource reload clears the unavailable set.</p>
     */
    private static void reportUnavailable(HudProgram<?> program, Exception failure) {
        Map<String, String> attributes = new LinkedHashMap<>();
        attributes.put("program", String.valueOf(program.id()));
        if (failure != null) {
            attributes.put("error", failure.getClass().getSimpleName());
        }
        diagnostics.publish(com.rheinmetal.tianshu.api.diagnostics.DiagnosticEvent.now(
                com.rheinmetal.tianshu.api.ModIdentity.MOD_ID,
                CODE_PROGRAM_UNAVAILABLE,
                com.rheinmetal.tianshu.api.diagnostics.DiagnosticSeverity.WARN,
                com.rheinmetal.tianshu.api.diagnostics.DiagnosticPrivacy.PUBLIC,
                attributes));
    }

    /** HUD quads composite in submission order, including where the chat overlay has written depth. */
    private static void beginOverlay(float alpha) {
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.disableDepthTest();
        RenderSystem.depthMask(false);
        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, alpha);
    }

    private static void endOverlay() {
        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
        RenderSystem.depthMask(true);
        RenderSystem.enableDepthTest();
    }

    private ResourceLocation resolve(String textureId) {
        if (textureId == null || textureId.isBlank() || missingTextures.contains(textureId)) {
            return null;
        }
        ResourceLocation cached = textures.get(textureId);
        if (cached != null) {
            return cached;
        }
        ResourceLocation location = ResourceLocation.tryParse(textureId);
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
