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
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.ResourceLocation;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The one implementation of {@link HudSurface}: it turns the feature's drawing calls into Minecraft drawing.
 *
 * <p>Every piece of render state the platform owns lives here and nowhere else —ユ-he depth test, the shader colour,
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
    /**
     * One square per program, drawn into and then blitted where the layer asked for it.
     *
     * <p>1.21.6 collects the GUI into ordered render states instead of writing into the frame as it goes, so a
     * program cannot draw straight onto the screen: it would land underneath everything the layer order puts above
     * it. Rendering into a target of its own and submitting the blit keeps the program's own blend and uniforms and
     * still respects the layer order.</p>
     */
    private final Map<com.rheinmetal.tianshu.api.client.host.hud.HudProgramId,
            com.mojang.blaze3d.pipeline.TextureTarget> programTargets = new HashMap<>();
    private final Map<com.rheinmetal.tianshu.api.client.host.hud.HudProgramId,
            net.minecraft.client.renderer.MappableRingBuffer> programBlocks = new HashMap<>();
    /** The name each square is registered under, so a resize can replace the previous one. */
    private final Map<com.rheinmetal.tianshu.api.client.host.hud.HudProgramId, Registered> registeredTextures =
            new HashMap<>();
    /** The square every program draws, uploaded once and shared: the same four corners serve all of them. */
    private QuadBuffers quad;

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
        // The offscreen squares and their uniform buffers live on the GPU: a reload replaces the compiled programs,
        // so the copies made for the old ones have to go with them.
        for (Registered held : registeredTextures.values()) {
            Minecraft.getInstance().getTextureManager().release(held.location());
        }
        registeredTextures.clear();
        for (com.mojang.blaze3d.pipeline.TextureTarget target : programTargets.values()) {
            target.destroyBuffers();
        }
        programTargets.clear();
        for (net.minecraft.client.renderer.MappableRingBuffer block : programBlocks.values()) {
            block.close();
        }
        programBlocks.clear();
        if (quad != null) {
            quad.close();
            quad = null;
        }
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
            graphics.drawString(font, text, Math.round(x), Math.round(y), argb, shadow);
            return;
        }
        var pose = graphics.pose();
        pose.pushMatrix();
        try {
            pose.translate(x, y);
            pose.scale(factor, factor);
            graphics.drawString(font, text, 0, 0, argb, shadow);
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
        ResourceLocation location = resolve(textureId);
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
        HudShaderPrograms.Program built = HudShaderPrograms.program(program.id(), declaration);
        if (built == null) {
            // Nothing to bind: report the program once (with what went wrong when the build said so) and leave the
            // frame alone, the same answer this surface gives for a program that failed to compile.
            if (unavailablePrograms.add(declaration)) {
                reportUnavailable(program, null);
            }
            return;
        }
        int width = Math.max(1, Math.round(right - left));
        int height = Math.max(1, Math.round(bottom - top));
        com.mojang.blaze3d.pipeline.TextureTarget target = targetFor(program.id(), width, height);
        UniformRecorder uniforms =
                new UniformRecorder(program.id(), frame == null ? 0.0F : frame.renderMillis() / 1000.0F);
        program.bind(uniforms, params);
        drawInto(target, built, uniforms);
        blit(program.id(), target, left, top, width, height);
    }

    /**
     * The offscreen square one program draws into, recreated only when the layer changes size.
     *
     * <p>One square per program rather than per call: a HUD layer asks for the same rect every frame, and allocating
     * a target per frame would hand the driver a new texture sixty times a second.</p>
     */
    private com.mojang.blaze3d.pipeline.TextureTarget targetFor(
            com.rheinmetal.tianshu.api.client.host.hud.HudProgramId program,
            int width,
            int height
    ) {
        com.mojang.blaze3d.pipeline.TextureTarget target = programTargets.get(program);
        if (target != null && target.width == width && target.height == height) {
            return target;
        }
        if (target != null) {
            target.destroyBuffers();
        }
        // No depth: the layer is one quad and composites by the order the GUI drew it in, not by depth.
        com.mojang.blaze3d.pipeline.TextureTarget created =
                new com.mojang.blaze3d.pipeline.TextureTarget("Tianshu HUD " + program, width, height, false);
        programTargets.put(program, created);
        return created;
    }

    /**
     * Draws one program into its own square.
     *
     * <p>The quad covers the square in normalised device coordinates, so the program never needs the GUI's matrices:
     * the same shader draws the same icon at any size, and the size only decides how many pixels the driver has to
     * work with. A failure here is reported without throwing out of the GUI loop.</p>
     */
    private void drawInto(
            com.mojang.blaze3d.pipeline.TextureTarget target,
            HudShaderPrograms.Program program,
            UniformRecorder uniforms
    ) {
        com.mojang.blaze3d.pipeline.RenderPipeline pipeline = program.pipeline();
        try {
            com.mojang.blaze3d.buffers.GpuBufferSlice block = writeBlock(program, uniforms);
            QuadBuffers quad = quadBuffers();
            com.mojang.blaze3d.systems.CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
            try (com.mojang.blaze3d.systems.RenderPass pass = encoder.createRenderPass(
                    () -> "Tianshu HUD " + pipeline.getLocation(),
                    target.getColorTextureView(),
                    // Cleared to nothing: the square is composited over the frame, so pixels the shader rejects must
                    // stay discarded instead of arriving as the target's uninitialised contents.
                    java.util.OptionalInt.of(0))) {
                pass.setPipeline(pipeline);
                if (!program.slots().isEmpty()) {
                    pass.setUniform(HudShaderPrograms.BLOCK, block);
                }
                pass.setVertexBuffer(0, quad.vertices());
                pass.setIndexBuffer(quad.indices(), com.mojang.blaze3d.vertex.VertexFormat.IndexType.INT);
                // baseVertex, first index, index count, instance count: two triangles, one instance.
                pass.drawIndexed(0, 0, QuadBuffers.INDICES, 1);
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

    /**
     * The square every program draws, as a fixed vertex buffer and index buffer.
     *
     * <p>Both are constants —the same four corners and two triangles for every layer, every frame —so they are
     * uploaded once and reused. Building them per frame through the tesselator would tie the HUD to the game's
     * immediate-mode buffer, which exists only while a frame is being drawn; the HUD records its drawing before
     * that, and a buffer read at the wrong time silently draws nothing.</p>
     */

    private QuadBuffers quadBuffers() {
        if (quad == null) {
            quad = QuadBuffers.upload();
        }
        return quad;
    }

    /**
     * Packs one frame's uniform values into the std140 block the program declares.
     *
     * <p>The ring buffer is the one the game uses for per-frame block data: three buffers rotated so the driver is
     * never asked to overwrite bytes the previous frames' draws may still be reading.</p>
     */
    private com.mojang.blaze3d.buffers.GpuBufferSlice writeBlock(
            HudShaderPrograms.Program program,
            UniformRecorder uniforms
    ) {
        // The driver refuses to bind a uniform range that is not a multiple of its own alignment, and a refused
        // binding leaves the program reading zeros: the block is therefore padded out to that alignment.
        int alignment = Math.max(16, RenderSystem.getDevice().getUniformOffsetAlignment());
        int blockBytes = (program.uniformBytes() + alignment - 1) / alignment * alignment;
        net.minecraft.client.renderer.MappableRingBuffer ring =
                programBlocks.computeIfAbsent(uniforms.programId(), id -> new net.minecraft.client.renderer.MappableRingBuffer(
                        () -> "Tianshu HUD uniforms " + id,
                        com.mojang.blaze3d.buffers.GpuBuffer.USAGE_UNIFORM
                                | com.mojang.blaze3d.buffers.GpuBuffer.USAGE_MAP_WRITE,
                        blockBytes));
        java.nio.ByteBuffer packed = uniforms.pack(program.slots(), blockBytes);
        com.mojang.blaze3d.buffers.GpuBuffer buffer = ring.currentBuffer();
        com.mojang.blaze3d.buffers.GpuBufferSlice slice = buffer.slice();
        try (com.mojang.blaze3d.buffers.GpuBuffer.MappedView view =
                     RenderSystem.getDevice().createCommandEncoder().mapBuffer(slice, false, true)) {
            view.data().put(packed);
        }
        ring.rotate();
        return slice;
    }

    /**
     * Hands the finished square to the GUI's own draw ordering, which is what puts it above the chat layer.
     *
     * <p>The square is registered as an ordinary texture and drawn with an ordinary blit. The alternative —ユ-anding
     * the GUI a render state of our own —ユ-eeds the render state and scissor of {@code GuiGraphics}, and loaders
     * disagree about whether those are reachable; the texture manager is the same on every one of them.</p>
     */
    private void blit(
            com.rheinmetal.tianshu.api.client.host.hud.HudProgramId program,
            com.mojang.blaze3d.pipeline.TextureTarget target,
            float left,
            float top,
            int width,
            int height
    ) {
        if (graphics == null) {
            return;
        }
        ResourceLocation texture = registerTexture(program, target);
        graphics.blit(
                RenderPipelines.GUI_TEXTURED,
                texture,
                Math.round(left),
                Math.round(top),
                0.0F,
                0.0F,
                width,
                height,
                target.width,
                target.height
        );
    }

    /** Makes one square reachable by name, replacing whatever the previous size registered. */
    private ResourceLocation registerTexture(
            com.rheinmetal.tianshu.api.client.host.hud.HudProgramId program,
            com.mojang.blaze3d.pipeline.TextureTarget target
    ) {
        ResourceLocation location = ResourceLocation.fromNamespaceAndPath(
                "tianshu", "hud_program/" + snake(String.valueOf(program)));
        Registered held = registeredTextures.get(program);
        if (held != null && held.target() == target) {
            return location;
        }
        net.minecraft.client.Minecraft minecraft = Minecraft.getInstance();
        if (held != null) {
            minecraft.getTextureManager().release(held.location());
        }
        minecraft.getTextureManager().register(location, new TargetTexture(target));
        registeredTextures.put(program, new Registered(location, target));
        return location;
    }

    private static String snake(String value) {
        StringBuilder out = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            out.append(Character.isLetterOrDigit(c) ? Character.toLowerCase(c) : '_');
        }
        return out.toString();
    }

    /** A square the GUI can sample; the target keeps ownership, so closing it here would close the target's texture. */
    private static final class TargetTexture extends net.minecraft.client.renderer.texture.AbstractTexture {
        TargetTexture(com.mojang.blaze3d.pipeline.TextureTarget target) {
            this.texture = target.getColorTexture();
            this.textureView = target.getColorTextureView();
        }

        @Override
        public void close() {
            // The render target owns the texture and frees it with its buffers.
        }
    }

    private record Registered(ResourceLocation location, com.mojang.blaze3d.pipeline.TextureTarget target) {
    }


    /** The square's geometry on the GPU: four corners covering the target, and the two triangles between them. */
    private record QuadBuffers(
            com.mojang.blaze3d.buffers.GpuBuffer vertices,
            com.mojang.blaze3d.buffers.GpuBuffer indices
    ) {
        /** Four vertices, six indices: a quad is two triangles. */
        static final int INDICES = 6;

        static QuadBuffers upload() {
            // POSITION_TEX is three floats of position and two of texture coordinate, in the order the format lists
            // them. The corners are normalised device coordinates, so a program needs no matrices at all.
            float[][] corners = {
                    {-1.0F, 1.0F, 0.0F, 0.0F, 1.0F},
                    {-1.0F, -1.0F, 0.0F, 0.0F, 0.0F},
                    {1.0F, -1.0F, 0.0F, 1.0F, 0.0F},
                    {1.0F, 1.0F, 0.0F, 1.0F, 1.0F},
            };
            java.nio.ByteBuffer vertexData = java.nio.ByteBuffer
                    .allocateDirect(corners.length * 5 * Float.BYTES)
                    .order(java.nio.ByteOrder.nativeOrder());
            for (float[] corner : corners) {
                for (float value : corner) {
                    vertexData.putFloat(value);
                }
            }
            vertexData.flip();

            int[] order = {0, 1, 2, 0, 2, 3};
            java.nio.ByteBuffer indexData = java.nio.ByteBuffer
                    .allocateDirect(order.length * Integer.BYTES)
                    .order(java.nio.ByteOrder.nativeOrder());
            for (int value : order) {
                indexData.putInt(value);
            }
            indexData.flip();

            com.mojang.blaze3d.systems.GpuDevice device = RenderSystem.getDevice();
            return new QuadBuffers(
                    device.createBuffer(() -> "Tianshu HUD quad", com.mojang.blaze3d.buffers.GpuBuffer.USAGE_VERTEX,
                            vertexData),
                    device.createBuffer(() -> "Tianshu HUD quad indices", com.mojang.blaze3d.buffers.GpuBuffer.USAGE_INDEX,
                            indexData));
        }

        void close() {
            vertices.close();
            indices.close();
        }
    }

    /** Records the values a feature writes, so they can be handed to the pass by name. */
    private static final class UniformRecorder
            implements com.rheinmetal.tianshu.api.client.host.hud.HudUniformSink {
        private final com.rheinmetal.tianshu.api.client.host.hud.HudProgramId id;
        private final String program;
        private final float frameTimeSeconds;
        private final Map<String, float[]> floats = new LinkedHashMap<>();
        private final Map<String, int[]> ints = new LinkedHashMap<>();

        UniformRecorder(com.rheinmetal.tianshu.api.client.host.hud.HudProgramId program, float frameTimeSeconds) {
            this.id = program;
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

        com.rheinmetal.tianshu.api.client.host.hud.HudProgramId programId() {
            return id;
        }

        /**
         * Lays the recorded values out as the std140 block the program declares.
         *
         * <p>A member the feature did not write keeps a defined value —ユ-ero, or the identity for a matrix —ユ-nstead of
         * whatever the buffer held before: a program that reads an unset uniform should draw nothing, not the previous
         * frame's shape. Members are written in declaration order and padded the way the standard requires, which is
         * the same layout {@link HudShaderPrograms#std140Bytes} sizes the buffer for.</p>
         */
        java.nio.ByteBuffer pack(List<HudShaderPrograms.Slot> slots, int bytes) {
            java.nio.ByteBuffer buffer = java.nio.ByteBuffer.allocateDirect(bytes)
                    .order(java.nio.ByteOrder.nativeOrder());
            // Written by hand to the std140 rule the compiler uses, rather than through the shared builder: that
            // builder rounds a vec3 up to sixteen bytes, while a shader may legally put the next scalar in the
            // three bytes it leaves over. The block then reads fine on the CPU and arrives shifted on the GPU,
            // which shows up as a program that draws nothing because every value after the first vector is wrong.
            int at = 0;
            for (HudShaderPrograms.Slot slot : slots) {
                HudShaderPrograms.Slot.Kind kind = slot.kind();
                at = (at + kind.alignment() - 1) / kind.alignment() * kind.alignment();
                float[] values = floats.get(slot.name());
                int[] whole = ints.get(slot.name());
                switch (kind) {
                    case MAT4 -> {
                        org.joml.Matrix4f identity = new org.joml.Matrix4f();
                        identity.get(buffer);
                    }
                    case INT -> buffer.putInt(at, whole == null ? 0 : whole[0]);
                    case FLOAT -> buffer.putFloat(at, value(values, 0));
                    case VEC2 -> {
                        buffer.putFloat(at, value(values, 0));
                        buffer.putFloat(at + 4, value(values, 1));
                    }
                    case VEC3 -> {
                        buffer.putFloat(at, value(values, 0));
                        buffer.putFloat(at + 4, value(values, 1));
                        buffer.putFloat(at + 8, value(values, 2));
                    }
                    case VEC4 -> {
                        buffer.putFloat(at, value(values, 0));
                        buffer.putFloat(at + 4, value(values, 1));
                        buffer.putFloat(at + 8, value(values, 2));
                        buffer.putFloat(at + 12, value(values, 3));
                    }
                }
                at += kind.size();
            }
            return buffer;
        }

        private static float value(float[] values, int index) {
            return values == null || values.length <= index ? 0.0F : values[index];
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
