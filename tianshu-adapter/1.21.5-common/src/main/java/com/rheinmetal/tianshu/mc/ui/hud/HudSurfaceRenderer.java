package com.rheinmetal.tianshu.mc.ui.hud;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.math.Axis;
import com.rheinmetal.tianshu.api.client.host.hud.HudFrameContext;
import com.rheinmetal.tianshu.api.client.host.hud.HudProgram;
import com.rheinmetal.tianshu.api.client.host.hud.HudSurface;
import com.rheinmetal.tianshu.api.client.host.hud.ScalableTextSurface;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;

import java.util.HashMap;
import java.util.HashSet;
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
    private final Set<String> unavailablePrograms = new HashSet<>();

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
        // Ask the catalogue now rather than trusting a start-up snapshot: a feature may declare its program after the
        // platform's registration pass, and a late declaration must still draw.
        String declaration = HudShaderPrograms.declaration(program.id());
        if (declaration == null) {
            declaration = com.rheinmetal.tianshu.api.client.host.hud.HudShaderCatalog.declarations().get(program.id());
        }
        if (declaration == null) {
            if (unavailablePrograms.add("undeclared:" + program.id())) {
                reportUnavailable(program, null);
            }
            return;
        }
        com.mojang.blaze3d.pipeline.RenderPipeline pipeline =
                HudShaderPrograms.pipeline(program.id(), declaration);
        if (pipeline == null) {
            // Nothing to bind: report the program once (with what went wrong when the build said so) and leave the
            // frame alone, the same answer this surface gives for a program that failed to compile.
            if (unavailablePrograms.add(declaration)) {
                reportUnavailable(program, null);
            }
            return;
        }
        org.joml.Matrix4f pose = graphics == null ? new org.joml.Matrix4f() : graphics.pose().last().pose();
        Quad quad = new Quad(pose, left, top, right, bottom);
        // The quad is built in GUI space; the matrices the shader expects are the ones the GUI pass already uses, so
        // the caller's pose stack has to be honoured the same way the posed rect path honours it.
        try (com.mojang.blaze3d.vertex.MeshData mesh = quad.build(pipeline)) {
            UniformRecorder uniforms = new UniformRecorder(program.id(), frame == null ? 0.0F : frame.renderMillis() / 1000.0F);
            program.bind(uniforms, params);
            draw(pipeline, mesh, uniforms);
        }
    }

    /**
     * Draws one quad with a feature's own pipeline.
     *
     * <p>1.21.5 has no immediate-mode shader draw: the pipeline is bound on a pass, the pass carries the uniforms,
     * and the vertex format supplies reusable immediate buffers. Those buffers are owned by the vertex format and
     * must remain open for later draws. A failure here is reported without throwing out of the GUI loop.</p>
     */
    private void draw(
            com.mojang.blaze3d.pipeline.RenderPipeline pipeline,
            com.mojang.blaze3d.vertex.MeshData mesh,
            UniformRecorder uniforms
    ) {
        com.mojang.blaze3d.vertex.VertexFormat format = pipeline.getVertexFormat();
        com.mojang.blaze3d.vertex.MeshData.DrawState drawState = mesh.drawState();
        java.nio.ByteBuffer indexData = mesh.indexBuffer();
        try {
            com.mojang.blaze3d.buffers.GpuBuffer vertices =
                    format.uploadImmediateVertexBuffer(mesh.vertexBuffer());
            com.mojang.blaze3d.buffers.GpuBuffer indices;
            com.mojang.blaze3d.vertex.VertexFormat.IndexType indexType;
            if (indexData != null) {
                indices = format.uploadImmediateIndexBuffer(indexData);
                indexType = drawState.indexType();
            } else {
                com.mojang.blaze3d.systems.RenderSystem.AutoStorageIndexBuffer sequentialIndices =
                        com.mojang.blaze3d.systems.RenderSystem.getSequentialBuffer(drawState.mode());
                indices = sequentialIndices.getBuffer(drawState.indexCount());
                indexType = sequentialIndices.type();
            }
            com.mojang.blaze3d.pipeline.RenderTarget target =
                    Minecraft.getInstance().getMainRenderTarget();
            com.mojang.blaze3d.systems.RenderPass pass = RenderSystem.getDevice()
                    .createCommandEncoder()
                    .createRenderPass(
                            target.getColorTexture(),
                            java.util.OptionalInt.empty(),
                            target.getDepthTexture(),
                            java.util.OptionalDouble.empty());
            try (pass) {
                pass.setPipeline(pipeline);
                pass.setUniform("ModelViewMat", RenderSystem.getModelViewMatrix());
                pass.setUniform("ProjMat", RenderSystem.getProjectionMatrix());
                uniforms.apply(pass);
                pass.setVertexBuffer(0, vertices);
                pass.setIndexBuffer(indices, indexType);
                pass.drawIndexed(0, drawState.indexCount());
            }
        } catch (RuntimeException broken) {
            unavailablePrograms.add(String.valueOf(pipeline.getLocation()));
            diagnostics.publish(com.rheinmetal.tianshu.api.diagnostics.DiagnosticEvent.now(
                    com.rheinmetal.tianshu.api.ModIdentity.MOD_ID,
                    CODE_PROGRAM_UNAVAILABLE,
                    com.rheinmetal.tianshu.api.diagnostics.DiagnosticSeverity.WARN,
                    com.rheinmetal.tianshu.api.diagnostics.DiagnosticPrivacy.PUBLIC,
                    Map.of("program", String.valueOf(pipeline.getLocation()),
                            "error", broken.getClass().getSimpleName())));
        }
    }

    /** One quad in GUI space, as the vertex buffer a POSITION_TEX pipeline expects. */
    private record Quad(org.joml.Matrix4f pose, float left, float top, float right, float bottom) {
        com.mojang.blaze3d.vertex.MeshData build(com.mojang.blaze3d.pipeline.RenderPipeline pipeline) {
            com.mojang.blaze3d.vertex.Tesselator tesselator = com.mojang.blaze3d.vertex.Tesselator.getInstance();
            com.mojang.blaze3d.vertex.BufferBuilder buffer =
                    tesselator.begin(com.mojang.blaze3d.vertex.VertexFormat.Mode.QUADS,
                            com.mojang.blaze3d.vertex.DefaultVertexFormat.POSITION_TEX);
            buffer.addVertex(pose, left, top, 0.0F).setUv(0.0F, 0.0F);
            buffer.addVertex(pose, left, bottom, 0.0F).setUv(0.0F, 1.0F);
            buffer.addVertex(pose, right, bottom, 0.0F).setUv(1.0F, 1.0F);
            buffer.addVertex(pose, right, top, 0.0F).setUv(1.0F, 0.0F);
            return buffer.buildOrThrow();
        }
    }

    /** Records the values a feature writes, so they can be handed to the pass by name. */
    private static final class UniformRecorder
            implements com.rheinmetal.tianshu.api.client.host.hud.HudUniformSink {
        private final String program;
        private final float frameTimeSeconds;
        private final Map<String, float[]> floats = new LinkedHashMap<>();
        private final Map<String, int[]> ints = new LinkedHashMap<>();

        UniformRecorder(com.rheinmetal.tianshu.api.client.host.hud.HudProgramId program, float frameTimeSeconds) {
            this.program = String.valueOf(program);
            this.frameTimeSeconds = frameTimeSeconds;
        }

        @Override
        public float frameTimeSeconds() {
            return frameTimeSeconds;
        }

        @Override
        public boolean setFloat(String name, float value) {
            return set(name, new float[]{value});
        }

        @Override
        public boolean setInt(String name, int value) {
            ints.put(name, new int[]{value});
            return true;
        }

        @Override
        public boolean setVec2(String name, float x, float y) {
            return set(name, new float[]{x, y});
        }

        @Override
        public boolean setVec3(String name, float x, float y, float z) {
            return set(name, new float[]{x, y, z});
        }

        @Override
        public boolean setVec4(String name, float x, float y, float z, float w) {
            return set(name, new float[]{x, y, z, w});
        }

        private boolean set(String name, float[] values) {
            if (name == null || name.isBlank()) {
                return false;
            }
            floats.put(name, values);
            return true;
        }

        void apply(com.mojang.blaze3d.systems.RenderPass pass) {
            for (Map.Entry<String, float[]> uniform : floats.entrySet()) {
                pass.setUniform(uniform.getKey(), uniform.getValue());
            }
            for (Map.Entry<String, int[]> uniform : ints.entrySet()) {
                pass.setUniform(uniform.getKey(), uniform.getValue());
            }
        }

        @Override
        public String toString() {
            return "uniforms(" + program + ")";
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
        // 1.21.5 moved the state calls off RenderSystem: blending and depth are still global state, just owned by the
        // OpenGL backend now. The shader colour stays where it was — it feeds the built-in uniforms.
        com.mojang.blaze3d.opengl.GlStateManager._enableBlend();
        com.mojang.blaze3d.opengl.GlStateManager._blendFuncSeparate(
                org.lwjgl.opengl.GL11.GL_SRC_ALPHA, org.lwjgl.opengl.GL11.GL_ONE_MINUS_SRC_ALPHA,
                org.lwjgl.opengl.GL11.GL_ONE, org.lwjgl.opengl.GL11.GL_ONE_MINUS_SRC_ALPHA);
        com.mojang.blaze3d.opengl.GlStateManager._disableDepthTest();
        com.mojang.blaze3d.opengl.GlStateManager._depthMask(false);
        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, alpha);
    }

    private static void endOverlay() {
        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
        com.mojang.blaze3d.opengl.GlStateManager._depthMask(true);
        com.mojang.blaze3d.opengl.GlStateManager._enableDepthTest();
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
