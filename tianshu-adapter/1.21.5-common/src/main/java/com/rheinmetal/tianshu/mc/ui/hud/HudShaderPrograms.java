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
 * feature still writes one declaration — {@code assets/<namespace>/shaders/core/<name>.json}, the same file it wrote
 * before — and this class turns it into a pipeline: the shader pair it names, the blend it asks for, and one uniform
 * slot for every uniform it lists. That keeps "which uniforms does this layer have" inside the feature's jar, which
 * is what the declaration was always for.</p>
 *
 * <p>A pipeline is built on the render thread the first time the layer is drawn, because the resource manager only
 * answers there and a feature can register its declaration after the game has loaded. A declaration that cannot be
 * read is remembered as such: the surface reports it once and draws nothing, exactly as it does for a program that
 * failed to compile, rather than a layer that silently disappears.</p>
 */
public final class HudShaderPrograms {
    private static final Map<HudProgramId, String> DECLARATIONS = new ConcurrentHashMap<>();
    private static final Map<HudProgramId, RenderPipeline> PIPELINES = new ConcurrentHashMap<>();
    private static final Map<HudProgramId, String> FAILURES = new ConcurrentHashMap<>();

    private HudShaderPrograms() {
    }

    public static void register(HudProgramId program, String shaderId) {
        Objects.requireNonNull(program, "program");
        PIPELINES.remove(program);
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

    /**
     * The pipeline for one program, built from its declaration on first use.
     *
     * @return the pipeline, or null when nothing was declared or the declaration could not be built
     */
    public static RenderPipeline pipeline(HudProgramId program) {
        return pipeline(program, program == null ? null : DECLARATIONS.get(program));
    }

    /**
     * The pipeline for one program, built from a declaration the caller just read.
     *
     * <p>The start-up pass copies the feature catalogue into this class, but a feature may declare a program after
     * that pass has run — the order of two client-start callbacks is not a contract. The surface therefore asks the
     * catalogue itself at draw time and hands the answer here, so a late declaration still draws.</p>
     */
    public static RenderPipeline pipeline(HudProgramId program, String declared) {
        if (program == null) {
            return null;
        }
        RenderPipeline ready = PIPELINES.get(program);
        if (ready != null) {
            return ready;
        }
        String declaration = declared == null || declared.isBlank() ? DECLARATIONS.get(program) : declared;
        if (declaration == null || FAILURES.containsKey(program)) {
            return null;
        }
        try {
            RenderPipeline built = build(program, declaration);
            PIPELINES.put(program, built);
            return built;
        } catch (RuntimeException broken) {
            FAILURES.put(program, broken.getClass().getSimpleName());
            return null;
        }
    }

    public static void clear() {
        DECLARATIONS.clear();
        PIPELINES.clear();
        FAILURES.clear();
    }

    private static RenderPipeline build(HudProgramId program, String declaration) {
        Declaration spec = read(declaration);
        ResourceLocation location = ResourceLocation.fromNamespaceAndPath(
                "tianshu_hud", snake(program.toString()));
        // The shader pair is named in the declaration with its namespace. The string overload of the builder reads
        // its argument as a path and keeps the vanilla namespace, which turns "ns:name" into an illegal path — the
        // parsed location carries the namespace the feature actually ships.
        ResourceLocation vertex = ResourceLocation.parse(spec.vertex());
        ResourceLocation fragment = ResourceLocation.parse(spec.fragment());
        RenderPipeline.Builder builder = RenderPipeline.builder()
                .withLocation(location)
                .withVertexShader(vertex)
                .withFragmentShader(fragment)
                .withVertexFormat(DefaultVertexFormat.POSITION_TEX, VertexFormat.Mode.QUADS)
                // The overlay is a picture on top of the frame: no depth, no culling, alpha blending as declared.
                .withDepthTestFunction(DepthTestFunction.NO_DEPTH_TEST)
                .withDepthWrite(false)
                .withCull(false)
                .withBlend(spec.blend());
        for (Map.Entry<String, UniformType> uniform : spec.uniforms().entrySet()) {
            builder.withUniform(uniform.getKey(), uniform.getValue());
        }
        return builder.build();
    }

    private static Declaration read(String declaration) {
        ResourceLocation id = ResourceLocation.parse(declaration);
        ResourceLocation path = ResourceLocation.fromNamespaceAndPath(
                id.getNamespace(), "shaders/core/" + id.getPath() + ".json");
        Resource resource = Minecraft.getInstance().getResourceManager().getResource(path)
                .orElseThrow(() -> new IllegalStateException("no shader declaration at " + path));
        JsonObject json;
        try (BufferedReader reader = resource.openAsReader()) {
            json = JsonParser.parseReader(reader).getAsJsonObject();
        } catch (java.io.IOException unreadable) {
            throw new IllegalStateException("unreadable shader declaration at " + path, unreadable);
        }
        String vertex = json.get("vertex").getAsString();
        String fragment = json.get("fragment").getAsString();
        BlendFunction blend = blend(json.has("blend") ? json.getAsJsonObject("blend") : null);
        Map<String, UniformType> uniforms = new LinkedHashMap<>();
        if (json.has("uniforms")) {
            JsonArray list = json.getAsJsonArray("uniforms");
            for (int i = 0; i < list.size(); i++) {
                JsonObject uniform = list.get(i).getAsJsonObject();
                String name = uniform.get("name").getAsString();
                String type = uniform.has("type") ? uniform.get("type").getAsString() : "float";
                int count = uniform.has("count") ? uniform.get("count").getAsInt() : 1;
                uniforms.put(name, uniformType(type, count));
            }
        }
        // A shader that samples a texture says so by declaring a sampler; the presence layers are procedural and
        // declare none, so the pipeline carries a sampler slot only when the declaration asks for one.
        if (json.has("samplers")) {
            for (var sampler : json.getAsJsonArray("samplers")) {
                uniforms.put(sampler.getAsString(), null);
            }
        }
        return new Declaration(vertex, fragment, blend, uniforms);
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

    static UniformType uniformType(String type, int count) {
        return switch (type) {
            case "matrix4x4" -> UniformType.MATRIX4X4;
            case "int" -> UniformType.INT;
            case "ivec3" -> UniformType.IVEC3;
            case "vec2" -> UniformType.VEC2;
            case "vec3" -> UniformType.VEC3;
            case "vec4" -> UniformType.VEC4;
            default -> switch (count) {
                case 2 -> UniformType.VEC2;
                case 3 -> UniformType.VEC3;
                case 4 -> UniformType.VEC4;
                default -> UniformType.FLOAT;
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
            Map<String, UniformType> uniforms
    ) {
    }

    /** The uniform slots of one declaration, in declaration order, for tests and diagnostics. */
    public static List<String> uniformNames(HudProgramId program) {
        String declaration = declaration(program);
        if (declaration == null) {
            return List.of();
        }
        try {
            return new ArrayList<>(read(declaration).uniforms().keySet());
        } catch (RuntimeException unreadable) {
            return List.of();
        }
    }
}
