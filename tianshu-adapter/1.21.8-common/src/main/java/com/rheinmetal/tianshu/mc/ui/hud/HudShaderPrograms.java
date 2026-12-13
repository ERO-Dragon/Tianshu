package com.rheinmetal.tianshu.mc.ui.hud;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.DepthTestFunction;
import com.mojang.blaze3d.shaders.UniformType;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.rheinmetal.tianshu.api.client.host.hud.HudProgramId;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;

import java.io.BufferedReader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The HUD shader declarations, one per feature-declared program id, and the pipelines built from them.
 *
 * <p>1.21.5 dropped {@code ShaderProgram}. Drawing now goes through a declared {@code RenderPipeline} that carries the
 * blend and depth state, and that pipeline is built in code instead of being handed to the game as a resource. A
 * feature still writes one declaration -?{@code assets/<namespace>/shaders/core/<name>.json}, the same file it wrote
 * before -?and this class turns it into a pipeline: the shader pair it names, the blend it asks for, and the uniform
 * block it declares. That keeps "which uniforms does this layer have" inside the feature's jar, which is what the
 * declaration was always for.</p>
 *
 * <p>1.21.6 removed single uniforms from the pipeline description: a program now receives its own values as one
 * std140 uniform block, and the members of that block are the declaration's uniform list in order. The block is
 * {@link #BLOCK}; its layout is published here so the surface can pack the values a feature writes without knowing
 * which program it is drawing. A feature's declaration is therefore read from its {@code _block} copy, which the
 * feature's own build derives from the declaration it already ships.</p>
 *
 * <p>A pipeline is built on the render thread the first time the layer is drawn, because the resource manager only
 * answers there and a feature can register its declaration after the game has loaded. A declaration that cannot be
 * read is remembered as such: the surface reports it once and draws nothing, exactly as it does for a program that
 * failed to compile, rather than a layer that silently disappears.</p>
 */
public final class HudShaderPrograms {
    /** The uniform block every HUD program receives its own values in. Both stages of a program declare it. */
    public static final String BLOCK = "HudUniforms";

    private static final Map<HudProgramId, String> DECLARATIONS = new ConcurrentHashMap<>();
    private static final Map<HudProgramId, Program> PROGRAMS = new ConcurrentHashMap<>();
    private static final Map<HudProgramId, String> FAILURES = new ConcurrentHashMap<>();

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

    /** A built pipeline together with the block layout its two stages share, in declaration order. */
    public record Program(RenderPipeline pipeline, List<Slot> slots, int uniformBytes) {
    }

    private HudShaderPrograms() {
    }

    public static void register(HudProgramId program, String shaderId) {
        Objects.requireNonNull(program, "program");
        PROGRAMS.remove(program);
        FAILURES.remove(program);
        if (shaderId == null || shaderId.isBlank()) {
            DECLARATIONS.remove(program);
        } else {
            DECLARATIONS.put(program, shaderId);
        }
    }

    /** The declared shader id, or null when the feature declared nothing for this program. */
    public static String declaration(HudProgramId program) {
        return program == null ? null : DECLARATIONS.get(program);
    }

    /** The built program for one declaration, or null when nothing was declared or the declaration is unusable. */
    public static Program program(HudProgramId program, String declared) {
        if (program == null) {
            return null;
        }
        Program ready = PROGRAMS.get(program);
        if (ready != null) {
            return ready;
        }
        String declaration = declared == null || declared.isBlank() ? DECLARATIONS.get(program) : declared;
        if (declaration == null || FAILURES.containsKey(program)) {
            return null;
        }
        try {
            Program built = build(program, declaration);
            PROGRAMS.put(program, built);
            return built;
        } catch (RuntimeException broken) {
            FAILURES.put(program, broken.getClass().getSimpleName());
            return null;
        }
    }

    public static void clear() {
        DECLARATIONS.clear();
        PROGRAMS.clear();
        FAILURES.clear();
    }

    private static Program build(HudProgramId program, String declaration) {
        Declaration spec = read(declaration);
        ResourceLocation location = ResourceLocation.fromNamespaceAndPath(
                "tianshu_hud", snake(program.toString()));
        // The shader pair is named in the declaration with its namespace. The string overload of the builder reads
        // its argument as a path and keeps the vanilla namespace, which turns "ns:name" into an illegal path, so
        // the parsed location carries the namespace the feature actually ships.
        ResourceLocation vertex = ResourceLocation.parse(spec.vertex());
        ResourceLocation fragment = ResourceLocation.parse(spec.fragment());
        RenderPipeline.Builder builder = RenderPipeline.builder()
                .withLocation(location)
                .withVertexShader(vertex)
                .withFragmentShader(fragment)
                .withVertexFormat(DefaultVertexFormat.POSITION_TEX, VertexFormat.Mode.TRIANGLES)
                // The overlay is a picture on top of the frame: no depth, no culling, alpha blending as declared.
                .withDepthTestFunction(DepthTestFunction.NO_DEPTH_TEST)
                .withDepthWrite(false)
                .withCull(false)
                .withBlend(spec.blend());
        if (!spec.slots().isEmpty()) {
            builder.withUniform(BLOCK, UniformType.UNIFORM_BUFFER);
        }
        for (String sampler : spec.samplers()) {
            builder.withSampler(sampler);
        }
        return new Program(builder.build(), List.copyOf(spec.slots()), std140Bytes(spec.slots()));
    }

    /**
     * The std140 size of one block.
     *
     * <p>Computed here rather than padded on the fly, because the buffer is allocated once per program and the packing
     * must not overrun it. A block is also rounded up to a vec4, which is what the driver rounds it to.</p>
     */
    static int std140Bytes(List<Slot> slots) {
        int end = 0;
        for (Slot slot : slots) {
            int alignment = slot.kind().alignment();
            end = (end + alignment - 1) / alignment * alignment;
            end += slot.kind().size();
        }
        return Math.max(16, (end + 15) / 16 * 16);
    }

    private static Declaration read(String declaration) {
        ResourceLocation id = ResourceLocation.parse(declaration);
        // 1.21.6 and later have no individual uniforms, so a program is only usable in the shape where its values
        // arrive as one block. The block form sits beside the loose one under the same name; a feature that ships
        // only the loose form is reported rather than drawn as a layer of zeros.
        ResourceLocation path = ResourceLocation.fromNamespaceAndPath(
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
        BlendFunction blend = blend(json.has("blend") ? json.getAsJsonObject("blend") : null);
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
        // A shader that samples a texture says so by declaring a sampler; the presence layers are procedural and
        // declare none, so the pipeline carries a sampler slot only when the declaration asks for one.
        List<String> samplers = new ArrayList<>();
        if (json.has("samplers")) {
            for (var sampler : json.getAsJsonArray("samplers")) {
                samplers.add(sampler.getAsString());
            }
        }
        return new Declaration(vertex, fragment, blend, slots, samplers);
    }

    private static BlendFunction blend(JsonObject blend) {
        if (blend == null) {
            return BlendFunction.TRANSLUCENT;
        }
        String func = blend.has("func") ? blend.get("func").getAsString() : "add";
        String src = blend.has("srcrgb") ? blend.get("srcrgb").getAsString() : "srcalpha";
        String dst = blend.has("dstrgb") ? blend.get("dstrgb").getAsString() : "1-srcalpha";
        if ("add".equals(func) && "srcalpha".equals(src) && "1-srcalpha".equals(dst)) {
            return BlendFunction.TRANSLUCENT;
        }
        if ("add".equals(func) && "one".equals(src) && "1-srcalpha".equals(dst)) {
            return BlendFunction.LIGHTNING;
        }
        if ("add".equals(func) && "one".equals(src) && "one".equals(dst)) {
            return BlendFunction.OVERLAY;
        }
        // Anything else is still an additive blend of the declared source onto the frame; saying so is closer than
        // refusing to draw the layer.
        return BlendFunction.TRANSLUCENT;
    }

    /**
     * The std140 type a declaration names.
     *
     * <p>Integer vectors are folded into their float form: the uniform sink a feature writes through carries scalars
     * and floats, so no program can supply integer components anyway, and a block member the feature cannot set is
     * worse than one it can.</p>
     */
    static Slot.Kind uniformType(String type, int count) {
        return switch (type) {
            case "matrix4x4" -> Slot.Kind.MAT4;
            case "int" -> Slot.Kind.INT;
            case "vec2", "ivec2" -> Slot.Kind.VEC2;
            case "vec3", "ivec3" -> Slot.Kind.VEC3;
            case "vec4", "ivec4" -> Slot.Kind.VEC4;
            default -> switch (count) {
                case 2 -> Slot.Kind.VEC2;
                case 3 -> Slot.Kind.VEC3;
                case 4 -> Slot.Kind.VEC4;
                default -> Slot.Kind.FLOAT;
            };
        };
    }

    private static String snake(String value) {
        StringBuilder out = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            out.append(Character.isLetterOrDigit(c) ? Character.toLowerCase(c) : '_');
        }
        return out.toString();
    }

    /** One declaration, read as the pipeline needs it. */
    private record Declaration(
            String vertex,
            String fragment,
            BlendFunction blend,
            List<Slot> slots,
            List<String> samplers
    ) {
    }

    /** The uniform slots of one declaration, in declaration order, for tests and diagnostics. */
    public static List<String> uniformNames(HudProgramId program) {
        String declaration = declaration(program);
        if (declaration == null) {
            return List.of();
        }
        try {
            List<String> names = new ArrayList<>();
            for (Slot slot : read(declaration).slots()) {
                names.add(slot.name());
            }
            return names;
        } catch (RuntimeException unreadable) {
            return List.of();
        }
    }
}
