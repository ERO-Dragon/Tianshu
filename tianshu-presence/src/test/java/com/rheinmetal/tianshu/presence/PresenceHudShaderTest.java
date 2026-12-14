package com.rheinmetal.tianshu.presence;

import com.rheinmetal.tianshu.api.client.host.hud.HudProgramId;
import com.rheinmetal.tianshu.api.client.host.hud.HudShaderCatalog;
import com.rheinmetal.tianshu.api.client.host.hud.HudUniformSink;
import com.rheinmetal.tianshu.presence.hud.PresenceHudProgram;
import com.rheinmetal.tianshu.presence.hud.PresenceHudShaderParams;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The shader assets and the uniform contract belong to presence, and presence declares them.
 *
 * <p>Two properties matter: the files live in presence's own namespace (the platform ships no visual for a feature),
 * and the declarations map each module-owned program id to that namespace. Moving or renaming a file without the
 * declaration — or the other way round — would make the icon silently invisible, so both are checked here. The binder
 * test keeps the parameter record and the shader's uniform names from drifting apart.</p>
 */
final class PresenceHudShaderTest {
    private static final Path SHADER_ROOT = Path.of("src/main/resources/assets/tianshu_presence/shaders");
    private static final Path SHADER_DIR = SHADER_ROOT.resolve("core");

    @Test
    void everyProgramIsDeclaredWithAPresenceAsset() {
        HudShaderCatalog.clear();
        try {
            PresenceHudShaders.declare();
            Map<HudProgramId, String> declared = HudShaderCatalog.declarations();

            assertEquals(4, declared.size());
            assertEquals("tianshu_presence:presence_partner_badge",
                    declared.get(com.rheinmetal.tianshu.presence.hud.PresenceBadgeProgram.INSTANCE.id()));
            for (PresenceHudProgram program : PresenceHudProgram.values()) {
                assertEquals("tianshu_presence:presence_" + program.name().toLowerCase(java.util.Locale.ROOT),
                        declared.get(program.id()));
            }
        } finally {
            HudShaderCatalog.clear();
        }
    }

    /**
     * Every Minecraft line must find the same declared program in this one jar.
     *
     * <p>The loaders disagree about where a program lives: up to 1.21.1 a declared id is looked up as
     * {@code shaders/core/<id>.json}, from 1.21.2 as {@code shaders/<id>.json}, and each line resolves the vertex and
     * fragment stages against its own layout. Shipping both copies is what lets one package run on every version, so
     * this checks that both copies exist, that they are byte-identical (a fix may not land in one and not the other),
     * and that every stage a config names is reachable from both layouts.</p>
     */
    @Test
    void oneJarServesEveryLoaderShaderLayout() throws Exception {
        HudShaderCatalog.clear();
        try {
            PresenceHudShaders.declare();
            Map<HudProgramId, String> declared = HudShaderCatalog.declarations();
            assertFalse(declared.isEmpty(), "presence declares its programs");

            for (String shaderId : declared.values()) {
                String resource = pathOf(shaderId) + ".json";
                Path legacy = SHADER_DIR.resolve(resource);
                Path current = SHADER_ROOT.resolve(resource);
                assertTrue(Files.isRegularFile(legacy), "1.21-1.21.1 cannot find " + legacy);
                assertTrue(Files.isRegularFile(current), "1.21.2 and later cannot find " + current);
                assertArrayEquals(Files.readAllBytes(legacy), Files.readAllBytes(current),
                        "both layouts must ship the same program: " + resource);

                String config = Files.readString(current, StandardCharsets.UTF_8);
                for (String stage : new String[]{"vertex", "fragment"}) {
                    String suffix = stage.equals("vertex") ? ".vsh" : ".fsh";
                    Matcher matcher = Pattern.compile("\"" + stage + "\": \"([^\"]+)\"").matcher(config);
                    assertTrue(matcher.find(), resource + " names its " + stage + " stage");
                    String stageFile = pathOf(matcher.group(1)) + suffix;
                    assertTrue(Files.isRegularFile(SHADER_DIR.resolve(stageFile)),
                            resource + " cannot reach its " + stage + " before 1.21.2");
                    assertTrue(Files.isRegularFile(SHADER_ROOT.resolve(stageFile)),
                            resource + " cannot reach its " + stage + " from 1.21.2 on");
                }
            }
        } finally {
            HudShaderCatalog.clear();
        }
    }

    /**
     * The jar must not ship the build-time include.
     *
     * <p>The sources keep {@code #include "presence_common.glsl"} and the build expands it into a standalone program,
     * because 1.21.2 compiles GLSL without any include support — a shipped {@code #include} is a compile error there and
     * the HUD layer silently disappears. The expansion is a resource filter, so nothing in the sources reveals a broken
     * pattern; only the packaged copy does. This checks the packaged copy when it exists.</p>
     */
    @Test
    void thePackagedProgramsCarryNoIncludeDirective() throws Exception {
        Path packaged = Path.of("build/resources/main/assets/tianshu_presence/shaders");
        if (!Files.isDirectory(packaged)) {
            return;
        }
        try (var paths = Files.walk(packaged)) {
            var programs = paths.filter(path -> path.toString().endsWith(".fsh")).toList();
            assertFalse(programs.isEmpty(), "the packaged shaders are there: " + packaged);
            for (Path program : programs) {
                assertFalse(Files.readString(program, StandardCharsets.UTF_8).contains("#include"),
                        program.getFileName() + " still contains #include; the resource filter did not match it");
            }
        }
    }

    /**
     * The packaged jar must carry a block-shaped copy of every program, because 1.21.6 removed individual uniforms.
     *
     * <p>The copy is generated at build time from the program's own declarations, so nothing in the sources shows
     * whether it came out right — the packaged files are the only place where a wrong order or a leftover loose
     * uniform would be visible. Order matters as much as presence: the platform packs the values in the order the
     * declaration lists them.</p>
     */
    @Test
    void thePackagedProgramsAlsoShipTheirUniformBlockForm() throws Exception {
        Path packaged = Path.of("build/resources/main/assets/tianshu_presence/shaders");
        try (var paths = Files.walk(SHADER_ROOT)) {
            var programs = paths.filter(path -> path.toString().endsWith(".fsh")).toList();
            assertFalse(programs.isEmpty());
            for (Path program : programs) {
                Path plain = packaged.resolve(SHADER_ROOT.relativize(program));
                String base = plain.getFileName().toString().replace(".fsh", "_block");
                String fragment = Files.readString(plain.resolveSibling(base + ".fsh"));
                String config = Files.readString(plain.resolveSibling(base + ".json"));
                var expected = LOOSE_UNIFORM.matcher(Files.readString(plain)).results()
                        .map(match -> match.group(1)).toList();
                assertFalse(expected.isEmpty(), plain.toString());
                assertFalse(LOOSE_UNIFORM.matcher(fragment).find(), base + " still declares loose uniforms");
                Matcher block = BLOCK.matcher(fragment);
                assertTrue(block.find(), base + " needs a std140 block");
                assertEquals(expected, MEMBER.matcher(block.group(1)).results()
                        .map(match -> match.group(1)).toList(), base + " GLSL members");
                assertEquals(expected, UNIFORM_NAME.matcher(config).results()
                        .map(match -> match.group(1)).toList(), base + " JSON members");
            }
        }
    }

    private static final Pattern LOOSE_UNIFORM = Pattern.compile("(?m)^\\s*uniform\\s+\\w+\\s+(\\w+)\\s*;");
    private static final Pattern BLOCK = Pattern.compile("(?s)layout\\(std140\\) uniform HudUniforms\\s*\\{(.*?)\\}");
    private static final Pattern MEMBER = Pattern.compile("\\w+\\s+(\\w+)\\s*;");
    private static final Pattern UNIFORM_NAME = Pattern.compile("\"name\"\\s*:\\s*\"(\\w+)\"");

    /** The asset path of a namespaced id: the namespace is presence's own, so only the path takes part. */
    private static String pathOf(String id) {
        return id.substring(id.indexOf(':') + 1);
    }

    @Test
    void eachProgramBindsTheUniformsItsShaderDeclares() {
        PresenceHudShaderParams params =
                new PresenceHudShaderParams(com.rheinmetal.tianshu.presence.hud.PresenceHudVisualParameters.forState(null, null), true);

        for (PresenceHudProgram program : PresenceHudProgram.values()) {
            RecordingSink sink = new RecordingSink();
            program.bind(sink, params);

            assertEquals(Set.of(
                    "Time", "Intensity", "Speed", "Convergence", "ShapeA", "Opacity", "Morph", "ShapeB", "Task"
            ), sink.names, program.id().toString());
        }
    }

    @Test
    void theDeclaredAssetsExistAndBlendWithAlpha() throws Exception {
        for (String shader : new String[]{
                "presence_preset_three.json", "presence_preset_four.json", "presence_preset_five.json"
        }) {
            Path path = SHADER_DIR.resolve(shader);
            assertTrue(Files.isRegularFile(path), "declared shader missing: " + path);
            String source = Files.readString(path, StandardCharsets.UTF_8);
            assertTrue(source.contains("\"srcrgb\": \"srcalpha\""), shader);
            assertTrue(source.contains("\"dstrgb\": \"1-srcalpha\""), shader);
            for (String uniform : new String[]{
                    "Time", "Intensity", "Speed", "Convergence", "ShapeA", "Opacity", "Morph", "ShapeB", "Task"
            }) {
                assertTrue(source.contains("\"name\": \"" + uniform + "\""),
                        shader + " must declare the shared uniform " + uniform);
            }
            assertTrue(source.contains("\"vertex\": \"tianshu_presence:presence_icon\""),
                    "the shared vertex stage must be presence's own: " + shader);
            assertFalse(source.contains("tianshu:hud_"), "no kernel-namespaced shader may be referenced");
        }
    }

    private static final class RecordingSink implements HudUniformSink {
        private final Set<String> names = new LinkedHashSet<>();

        @Override
        public float frameTimeSeconds() {
            return 1.25F;
        }

        @Override
        public boolean setFloat(String name, float value) {
            names.add(name);
            return true;
        }

        @Override
        public boolean setInt(String name, int value) {
            names.add(name);
            return true;
        }

        @Override
        public boolean setVec2(String name, float x, float y) {
            names.add(name);
            return true;
        }

        @Override
        public boolean setVec3(String name, float x, float y, float z) {
            names.add(name);
            return true;
        }

        @Override
        public boolean setVec4(String name, float x, float y, float z, float w) {
            names.add(name);
            return true;
        }
    }
}
