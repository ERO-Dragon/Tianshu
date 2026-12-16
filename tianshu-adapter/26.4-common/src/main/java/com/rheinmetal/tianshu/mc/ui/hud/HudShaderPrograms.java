package com.rheinmetal.tianshu.mc.ui.hud;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.rheinmetal.tianshu.api.client.host.hud.HudProgramId;
import com.rheinmetal.tianshu.api.client.host.hud.HudShaderCatalog;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiPipeline;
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

/** Compiles HUD pipelines off-thread and installs their finished GPU resources on the render thread. */
public final class HudShaderPrograms {
    static final String BLOCK = "HudUniforms";

    private static final Map<HudProgramId, String> DECLARATIONS = new ConcurrentHashMap<>();
    private static final Map<HudProgramId, Generation> PROGRAMS = new ConcurrentHashMap<>();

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

    /** A drawable and its matching parameters always change together. */
    record Program(CompiledRenderPipeline compiled, GuiPipeline composite, HudUniformBlock uniforms) {}

    /** Each reload gets a fresh request and keeps the old drawable until its replacement is ready. */
    static final class Generation {
        private final GpuDevice device;
        private Program drawable;
        private boolean started;
        private String failure;

        private Generation(GpuDevice device, Program drawable) {
            this.device = device;
            this.drawable = drawable;
        }

        Program drawable() {
            return drawable;
        }

        String takeFailure() {
            String reason = failure;
            failure = null;
            return reason;
        }

        private void replace(Program replacement) {
            Program previous = drawable;
            drawable = replacement;
            if (previous != null) {
                previous.compiled().close();
            }
        }
    }

    private HudShaderPrograms() {}

    public static void register(HudProgramId program, String shaderId) {
        Objects.requireNonNull(program, "program");
        Generation previous = PROGRAMS.remove(program);
        if (previous != null) {
            previous.replace(null);
        }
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

    static Generation program(HudProgramId id, String declaration) {
        GpuDevice device = RenderSystem.getDevice();
        Generation current = PROGRAMS.get(id);
        if (current == null || current.device != device) {
            if (current != null) {
                current.replace(null);
            }
            current = new Generation(device, null);
            PROGRAMS.put(id, current);
        }
        if (!current.started) {
            current.started = true;
            try {
                compile(id, declaration, current);
            } catch (RuntimeException failure) {
                // A malformed declaration is a failed reload too. Keep the previous drawable.
                current.failure = failure.toString();
            }
        }
        return current;
    }

    static void invalidate() {
        PROGRAMS.replaceAll((id, old) -> new Generation(old.device, old.drawable));
    }

    public static void clear() {
        DECLARATIONS.clear();
        // The JVM fallback hook runs without a graphics context.
        if (RenderSystem.isOnRenderThread()) {
            PROGRAMS.values().forEach(generation -> generation.replace(null));
        }
        PROGRAMS.clear();
    }

    private static void compile(HudProgramId id, String declaration, Generation generation) {
        Declaration spec = read(declaration);
        HudUniformBlock uniforms = new HudUniformBlock(spec.slots());
        RenderPipeline pipeline = pipeline(declaration, spec);
        Minecraft client = Minecraft.getInstance();
        var builder = RenderSystem.getPipelineBuilder();
        var source = new ResourceShaderSource(client.getResourceManager());
        CompletableFuture.supplyAsync(() -> {
            try (source) {
                return builder.compilePipeline(pipeline, HudDrawSlots.SLOT_PASS.subpass(0), source);
            }
        }, Util.backgroundExecutor())
                .thenApplyAsync(CompiledRenderPipeline.Pending::finishCompile, client)
                .whenCompleteAsync((compiled, error) -> {
                    if (compiled == null) {
                        String reason = error == null ? "the pipeline did not compile" : error.toString();
                        String missing = source.problem();
                        generation.failure = missing == null ? reason : reason + " [" + missing + "]";
                    } else if (PROGRAMS.get(id) != generation) {
                        // Reload, replacement or shutdown retired the request during compilation.
                        compiled.close();
                    } else {
                        generation.replace(new Program(compiled, spec.composite(), uniforms));
                    }
                }, client);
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
                .withColorTargetState(new ColorTargetState(Optional.empty(), ColorTargetState.WRITE_ALL))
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
        GuiPipeline composite = composite(json.has("blend") ? json.getAsJsonObject("blend") : null);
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

    private static GuiPipeline composite(JsonObject blend) {
        if (blend == null) {
            return GuiPipeline.TEXTURED;
        }
        String func = blend.has("func") ? blend.get("func").getAsString() : "add";
        String src = blend.has("srcrgb") ? blend.get("srcrgb").getAsString() : "srcalpha";
        String dst = blend.has("dstrgb") ? blend.get("dstrgb").getAsString() : "1-srcalpha";
        if ("add".equals(func) && "one".equals(src) && "1-srcalpha".equals(dst)) {
            return GuiPipeline.TEXTURED_PREMULTIPLIED_ALPHA;
        }
        if ("add".equals(func) && "one".equals(src) && "one".equals(dst)) {
            // Vanilla's textured GUI pipeline with additive blending.
            return GuiPipeline.NAUSEA_OVERLAY;
        }
        return GuiPipeline.TEXTURED;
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
            GuiPipeline composite,
            List<Slot> slots
    ) {}
}
