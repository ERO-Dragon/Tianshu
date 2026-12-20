package com.rheinmetal.tianshu.mc.ui.hud;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.ShaderSource;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.rheinmetal.tianshu.api.client.host.hud.HudProgramId;
import com.rheinmetal.tianshu.api.client.host.hud.HudShaderCatalog;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.util.Util;

import java.io.BufferedReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

/**
 * Resolves feature declarations and compiles each HUD pipeline in the background.
 *
 * <p>26.3 splits what used to be one synchronous call in two: a device compiles a pipeline <em>with</em> the shader
 * source that satisfies it, off the render thread, and answers with a {@code Pending} that only becomes a drawable
 * {@code CompiledRenderPipeline} once the render thread finishes it. A program therefore has states, and this class
 * is where they live:</p>
 *
 * <ul>
 *   <li><b>compiling</b> — that layer draws nothing this frame; the frame never waits for a compile;</li>
 *   <li><b>drawable</b> — the compiled pipeline the draws bind;</li>
 *   <li><b>failed</b> — the compile came back {@code Pending.NULL}, which finishes as null. The last generation that
 *       did compile keeps drawing and one diagnostic names the declaration. A failed generation is not retried on
 *       every frame — that would compile on every frame; a resource reload or registering the program again starts a
 *       new one.</li>
 * </ul>
 *
 * <p>That is why the current generation and the last compiled one are kept apart: the next draw asks for the current
 * generation, and the last good one is what answers while that one is not drawable yet.</p>
 */
public final class HudShaderPrograms {
    static final String BLOCK = "HudUniforms";

    private static final Map<HudProgramId, String> DECLARATIONS = new ConcurrentHashMap<>();
    /** The generation the next draw asks for: building, compiling, drawable or failed. */
    private static final Map<HudProgramId, Program> PROGRAMS = new ConcurrentHashMap<>();
    /** The newest generation that compiled, kept drawable while a newer one is compiling or has failed. */
    private static final Map<HudProgramId, Program> LAST_GOOD = new ConcurrentHashMap<>();
    /** Orders generations, so a compile that lands after a reload cannot replace a newer one. */
    private static final AtomicLong SEQUENCE = new AtomicLong();

    /** Active shader-source generation. Retired generations stay alive through their outstanding leases. */
    private static final ShaderSources SHADERS = new ShaderSources();

    /** One declared uniform: the name a feature writes and the std140 type that name occupies in the block. */
    public record Slot(String name, Kind kind) {
        /** The std140 types a HUD declaration may use. */
        public enum Kind {
            FLOAT(4, 4),
            INT(4, 4),
            VEC2(8, 8),
            VEC3(16, 12),
            VEC4(16, 16),
            MAT4(16, 64);

            private final int alignment;
            private final int size;

            Kind(int alignment, int size) {
                this.alignment = alignment;
                this.size = size;
            }

            int alignment() {
                return alignment;
            }

            int size() {
                return size;
            }
        }
    }

    /**
     * One generation of one program.
     *
     * <p>The declaration is read and the pipeline described synchronously — both are cheap and both decide whether
     * the program is usable at all. Only the compile is asynchronous, so {@link #compiled()} stays null until the
     * device answers.</p>
     */
    static final class Program {
        private final HudProgramId id;
        private final long sequence;
        private final RenderPipeline pipeline;
        private final RenderPipeline composite;
        private final HudUniformBlock uniforms;
        private final GpuDevice device;
        private volatile CompiledRenderPipeline compiled;
        private volatile String failure;
        private volatile boolean retired;

        private Program(HudProgramId id, long sequence, RenderPipeline pipeline, RenderPipeline composite,
                        HudUniformBlock uniforms, GpuDevice device) {
            this.id = id;
            this.sequence = sequence;
            this.pipeline = pipeline;
            this.composite = composite;
            this.uniforms = uniforms;
            this.device = device;
        }

        HudProgramId id() {
            return id;
        }

        long sequence() {
            return sequence;
        }

        RenderPipeline pipeline() {
            return pipeline;
        }

        RenderPipeline composite() {
            return composite;
        }

        HudUniformBlock uniforms() {
            return uniforms;
        }

        /** The compiled pipeline the pass binds; null while compiling, after a failure, or after being dropped. */
        CompiledRenderPipeline compiled() {
            return compiled;
        }

        boolean drawable() {
            return compiled != null;
        }

        /** The reason the compile answered nothing, or null while it is still on its way. */
        String failure() {
            return failure;
        }

        /** Whether this generation can still be drawn on the device that is current now. */
        boolean onDevice(GpuDevice current) {
            return device == current;
        }

        /** Whether this generation has been dropped, which is how a compile still in flight learns it is unwanted. */
        boolean retired() {
            return retired;
        }

        private void succeed(CompiledRenderPipeline compiled) {
            this.compiled = compiled;
            this.failure = null;
        }

        private void fail(String reason) {
            this.failure = reason;
        }

        /** Drops this generation: nothing draws with it again, and a compile still in flight lands into a bin. */
        private void retire() {
            retired = true;
            closeCompiled();
        }

        private void closeCompiled() {
            CompiledRenderPipeline current = compiled;
            compiled = null;
            if (current != null) {
                current.close();
            }
        }
    }

    private HudShaderPrograms() {}

    public static void register(HudProgramId program, String shaderId) {
        Objects.requireNonNull(program, "program");
        drop(program);
        if (shaderId == null || shaderId.isBlank()) {
            DECLARATIONS.remove(program);
        } else {
            DECLARATIONS.put(program, shaderId);
        }
    }

    static String declaration(HudProgramId program) {
        // Features can register after the loader's initial pass.
        return DECLARATIONS.computeIfAbsent(program, id -> HudShaderCatalog.declarations().get(id));
    }

    /**
     * The program to draw with, or null when this frame has nothing to draw for it.
     *
     * <p>Null is a normal answer, not a failure: the first frame of a program is spent compiling it. The caller
     * distinguishes the two through {@link #failure}.
     */
    static Program program(HudProgramId program, String declared) {
        Program current = PROGRAMS.get(program);
        if (current == null) {
            current = PROGRAMS.computeIfAbsent(program, id -> start(id, declared));
        }
        if (current.drawable()) {
            return current;
        }
        Program fallback = LAST_GOOD.get(program);
        if (fallback != null && fallback != current && fallback.drawable()
                && fallback.onDevice(RenderSystem.getDevice())) {
            return fallback;
        }
        return null;
    }

    /** Why the current generation of a program cannot be drawn, or null when it simply has not compiled yet. */
    static String failure(HudProgramId program) {
        Program current = PROGRAMS.get(program);
        return current == null ? null : current.failure();
    }

    /** Drops every compiled generation but leaves the declarations: the next draw rebuilds from the same files. */
    static void invalidate() {
        PROGRAMS.clear();
        // LAST_GOOD is deliberately left alone: a reload must not blank the HUD while the replacement compiles, and
        // the last compiled pipeline is exactly what keeps drawing in the meantime.
        retireShaders();
    }

    public static void clear() {
        DECLARATIONS.clear();
        List<HudProgramId> live = new ArrayList<>(PROGRAMS.keySet());
        live.addAll(LAST_GOOD.keySet());
        for (HudProgramId program : live) {
            drop(program);
        }
        PROGRAMS.clear();
        LAST_GOOD.clear();
        retireShaders();
    }

    private static void drop(HudProgramId program) {
        Program current = PROGRAMS.remove(program);
        if (current != null) {
            current.retire();
        }
        Program good = LAST_GOOD.remove(program);
        if (good != null && good != current) {
            good.retire();
        }
    }

    private static Program start(HudProgramId id, String declaration) {
        Declaration spec = read(declaration);
        RenderPipeline pipeline = pipeline(declaration, spec);
        GpuDevice device = RenderSystem.getDevice();
        Program program = new Program(id, SEQUENCE.incrementAndGet(), pipeline, spec.composite(),
                new HudUniformBlock(spec.slots()), device);
        compile(program);
        return program;
    }

    private static void compile(Program program) {
        ShaderSources.Generation generation = acquireShaders();
        if (generation == null) {
            program.fail("no shader source: the client has no resource manager yet");
            return;
        }
        ShaderSource source = generation.source();
        CompletableFuture<CompiledRenderPipeline.Pending> pending;
        try {
            pending = RenderSystem.getDevice().compilePipeline(program.pipeline(), source, Util.backgroundExecutor());
        } catch (RuntimeException rejected) {
            releaseShaders(generation);
            program.fail(rejected.getClass().getSimpleName()
                    + (rejected.getMessage() == null ? "" : ": " + rejected.getMessage()));
            return;
        }
        // finishCompile() is a render-thread call — it is where the backend actually creates the program object — so
        // the answer hops back here instead of being finished on the worker that compiled it.
        var clientExecutor = Minecraft.getInstance();
        settleOnClientThread(
                pending.thenApplyAsync(CompiledRenderPipeline.Pending::finishCompile, clientExecutor),
                clientExecutor,
                (compiled, error) -> {
                    try {
                        settle(program, compiled, error, source);
                    } finally {
                        releaseShaders(generation);
                    }
                });
    }

    /** Keeps both successful and exceptional compile settlement on the client thread. */
    static <T> void settleOnClientThread(CompletableFuture<T> completion, Executor clientExecutor,
                                         BiConsumer<? super T, ? super Throwable> settlement) {
        completion.whenCompleteAsync(settlement, clientExecutor);
    }

    private static void settle(Program program, CompiledRenderPipeline compiled, Throwable error, ShaderSource source) {
        if (compiled == null || error != null) {
            String reason = error == null
                    ? "the pipeline did not compile"
                    : error.getClass().getSimpleName() + (error.getMessage() == null ? "" : ": " + error.getMessage());
            String missing = source instanceof ResourceShaderSource resource ? resource.problem() : null;
            program.fail(missing == null ? reason : reason + " [" + missing + "]");
            return;
        }
        if (program.retired()) {
            // Registered again or cleared while this compile was in flight: the answer belongs to nobody.
            compiled.close();
            return;
        }
        program.succeed(compiled);
        LAST_GOOD.merge(program.id(), program, (existing, fresh) -> {
            if (existing == fresh || existing.sequence() > fresh.sequence()) {
                // A generation that has already been replaced landed late; the newer one keeps the slot.
                fresh.retire();
                return existing;
            }
            existing.retire();
            return fresh;
        });
    }

    /**
     * The shader source every compile in this resource generation shares.
     *
     * <p>Reading the include tree is a pack walk, so one source serves every program of a generation, and it is
     * closed once the last compile that might still consult it has finished. Everything here runs on the client
     * thread — builds come from the HUD draw, settles from the client-thread continuation — but the shader source
     * itself is consulted from the compile workers, which is why it is only handed out while it is open.</p>
     */
    private static ShaderSources.Generation acquireShaders() {
        return SHADERS.acquire(HudShaderPrograms::newShaderSource);
    }

    private static ShaderSource newShaderSource() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.getResourceManager() == null) {
            return null;
        }
        return ResourceShaderSource.of(minecraft.getResourceManager());
    }

    private static void releaseShaders(ShaderSources.Generation generation) {
        SHADERS.release(generation);
    }

    private static void retireShaders() {
        SHADERS.retire();
    }

    /** Owns the current resource source and keeps retired sources alive only for compiles already using them. */
    static final class ShaderSources {
        private Generation current;

        Generation acquire(Supplier<ShaderSource> sourceFactory) {
            if (current == null) {
                ShaderSource source = sourceFactory.get();
                if (source == null) {
                    return null;
                }
                current = new Generation(source);
            }
            current.retain();
            return current;
        }

        void release(Generation generation) {
            if (generation.release()) {
                if (current == generation) {
                    current = null;
                }
                generation.close();
            }
        }

        void retire() {
            Generation retired = current;
            current = null;
            if (retired != null) {
                retired.closeIfUnused();
            }
        }

        static final class Generation {
            private final ShaderSource source;
            private int users;
            private boolean closed;

            private Generation(ShaderSource source) {
                this.source = source;
            }

            ShaderSource source() {
                return source;
            }

            private void retain() {
                if (closed) {
                    throw new IllegalStateException("Cannot retain a closed shader source generation");
                }
                users++;
            }

            private boolean release() {
                if (users == 0) {
                    throw new IllegalStateException("Shader source generation has no outstanding compile");
                }
                users--;
                return users == 0;
            }

            private void closeIfUnused() {
                if (users == 0) {
                    close();
                }
            }

            private void close() {
                if (!closed) {
                    closed = true;
                    source.close();
                }
            }
        }
    }

    private static RenderPipeline pipeline(String declaration, Declaration spec) {
        RenderPipeline.Builder builder = RenderPipeline.builder()
                .withLocation(Identifier.parse(declaration).withPrefix("hud/"))
                .withVertexShader(coreShader(spec.vertex()))
                .withFragmentShader(coreShader(spec.fragment()))
                // 26.2 states the primitive layout in two parts: which binding carries which vertex format, and how
                // those vertices are assembled. The quad is a triangle strip on binding 0, as before.
                .withVertexBinding(0, DefaultVertexFormat.POSITION_TEX)
                .withPrimitiveTopology(PrimitiveTopology.TRIANGLE_STRIP)
                .withCull(false)
                // 26.x states the draw as two independent parts instead of a blend flag plus a depth test: the colour
                // target carries the blend (and its write mask), the depth-stencil state carries the test. The GUI
                // applies the declared blend once, when the finished image reaches the frame, so the colour target
                // has none; and an absent depth-stencil state is what makes the pass depth-less, as before.
                .withColorTargetState(new ColorTargetState(Optional.empty(), GpuFormat.RGBA8_UNORM, ColorTargetState.WRITE_ALL))
                .withDepthStencilState(Optional.empty());
        if (!spec.slots().isEmpty()) {
            builder.withBindGroupLayout(BindGroupLayout.builder().withUniform(BLOCK, UniformType.UNIFORM_BUFFER).build());
        }
        return builder.build();
    }

    /**
     * The declarations this adapter reads live under {@code shaders/core}. Earlier pipeline APIs implied that path;
     * RenderPearl's shader source converter instead treats the identifier path as relative to {@code shaders}.
     */
    static Identifier coreShader(String shader) {
        Identifier id = Identifier.parse(shader);
        return id.getPath().startsWith("core/")
                ? id
                : Identifier.fromNamespaceAndPath(id.getNamespace(), "core/" + id.getPath());
    }

    private static Declaration read(String declaration) {
        Identifier id = Identifier.parse(declaration);
        // 1.21.6 and later have no individual uniforms, so a program is only usable in the shape where its values
        // arrive as one block. The block form sits beside the loose one under the same name; a feature that ships
        // only the loose form is reported rather than drawn as a layer of zeros.
        Identifier path = Identifier.fromNamespaceAndPath(
                id.getNamespace(), "shaders/core/" + id.getPath() + "_block.json");
        Resource resource = Minecraft.getInstance().getResourceManager().getResource(path)
                .orElseThrow(() -> new IllegalStateException("no block shader declaration at " + path));
        JsonObject json;
        try (BufferedReader reader = resource.openAsReader()) {
            json = JsonParser.parseReader(reader).getAsJsonObject();
        } catch (java.io.IOException unreadable) {
            throw new IllegalStateException("unreadable shader declaration at " + path, unreadable);
        }
        String vertex = json.get("vertex").getAsString();
        String fragment = json.get("fragment").getAsString();
        RenderPipeline composite = composite(json.has("blend") ? json.getAsJsonObject("blend") : null);
        List<Slot> slots = new ArrayList<>();
        if (json.has("uniforms")) {
            JsonArray list = json.getAsJsonArray("uniforms");
            for (int i = 0; i < list.size(); i++) {
                JsonObject uniform = list.get(i).getAsJsonObject();
                String name = uniform.get("name").getAsString();
                String type = uniform.has("type") ? uniform.get("type").getAsString() : "float";
                int count = uniform.has("count") ? uniform.get("count").getAsInt() : 1;
                slots.add(new Slot(name, uniformType(type, count)));
            }
        }
        if (json.has("samplers") && json.getAsJsonArray("samplers").size() > 0) {
            throw new IllegalArgumentException("HUD programs cannot bind texture samplers: " + path);
        }
        return new Declaration(vertex, fragment, composite, slots);
    }

    private static RenderPipeline composite(JsonObject blend) {
        if (blend == null) {
            return RenderPipelines.GUI_TEXTURED;
        }
        String func = blend.has("func") ? blend.get("func").getAsString() : "add";
        String src = blend.has("srcrgb") ? blend.get("srcrgb").getAsString() : "srcalpha";
        String dst = blend.has("dstrgb") ? blend.get("dstrgb").getAsString() : "1-srcalpha";
        if ("add".equals(func) && "one".equals(src) && "1-srcalpha".equals(dst)) {
            return RenderPipelines.GUI_TEXTURED_PREMULTIPLIED_ALPHA;
        }
        if ("add".equals(func) && "one".equals(src) && "one".equals(dst)) {
            // Vanilla's textured GUI pipeline with additive blending.
            return RenderPipelines.GUI_NAUSEA_OVERLAY;
        }
        return RenderPipelines.GUI_TEXTURED;
    }

    /** Reject layouts the sink cannot write before computing offsets for the remaining members. */
    static Slot.Kind uniformType(String type, int count) {
        Slot.Kind kind = switch (type) {
            case "mat4", "matrix4x4" -> Slot.Kind.MAT4;
            case "int" -> Slot.Kind.INT;
            case "vec2" -> Slot.Kind.VEC2;
            case "vec3" -> Slot.Kind.VEC3;
            case "vec4" -> Slot.Kind.VEC4;
            case "float" -> switch (count) {
                case 1 -> Slot.Kind.FLOAT;
                case 2 -> Slot.Kind.VEC2;
                case 3 -> Slot.Kind.VEC3;
                case 4 -> Slot.Kind.VEC4;
                default -> throw new IllegalArgumentException("Unsupported HUD float count " + count);
            };
            default -> throw new IllegalArgumentException("Unsupported HUD uniform type " + type);
        };
        if (count != 1 && count != kind.size() / Float.BYTES) {
            throw new IllegalArgumentException("Invalid HUD component count for " + type + ": " + count);
        }
        return kind;
    }

    private record Declaration(
            String vertex,
            String fragment,
            RenderPipeline composite,
            List<Slot> slots
    ) {}
}
