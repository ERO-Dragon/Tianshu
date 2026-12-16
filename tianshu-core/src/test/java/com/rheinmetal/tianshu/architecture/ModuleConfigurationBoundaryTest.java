package com.rheinmetal.tianshu.architecture;

import com.rheinmetal.tianshu.testkit.AdapterSources;
import org.junit.jupiter.api.Assumptions;
import com.rheinmetal.tianshu.testkit.WorkspacePaths;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertTrue;

class ModuleConfigurationBoundaryTest {
    /**
     * Feature sources live beside the kernel, not inside it. The old root pointed at tianshu-core's own
     * {@code src/main/java}, so every scan below read an empty tree and the gate could never fail.
     */
    private static final Path REPO_ROOT = WorkspacePaths.require("..");
    private static final Map<String, Path> FUNCTION_SOURCES = functionSources();
    private static final Path NEOFORGE_SOURCES = AdapterSources.findAdapter("-neoforge",
            "src/main/java/com/rheinmetal/tianshu/neoforge/bootstrap/NeoForgeClientBootstrap.java")
            .map(path -> path.resolve("src/main/java")).orElse(null);

    @Test
    void functionModulesMustNotDependOnAggregateHostConfiguration() throws Exception {
        List<String> violations = FUNCTION_SOURCES.values().stream()
                .flatMap(root -> violations(root, "ITianshuConfig").stream())
                .toList();

        assertTrue(
                violations.isEmpty(),
                () -> "function modules must receive bounded configuration ports, not ITianshuConfig:\n"
                        + String.join("\n", violations)
        );
    }

    @Test
    void modulesMustNotDependOnAnotherModulesConfigurationPort() throws Exception {
        assertNoConfigurationDependency("tianshu-intake",
                "weaving.settings.WeavingConfiguration",
                "echo.settings.EchoConfiguration",
                "dubhe.shared.storage.DubheStorageConfiguration");
        assertNoConfigurationDependency("tianshu-weaving",
                "intake.settings.IntakeConfiguration",
                "echo.settings.EchoConfiguration",
                "dubhe.shared.storage.DubheStorageConfiguration");
        assertNoConfigurationDependency("tianshu-echo",
                "intake.settings.IntakeConfiguration",
                "weaving.settings.WeavingConfiguration",
                "dubhe.shared.storage.DubheStorageConfiguration");
        assertNoConfigurationDependency("tianshu-dubhe",
                "intake.settings.IntakeConfiguration",
                "weaving.settings.WeavingConfiguration",
                "echo.settings.EchoConfiguration");
    }

    @Test
    void neoforgeKeepsOneTomlConfigurationOwnerPerSide() throws Exception {
        Assumptions.assumeTrue(NEOFORGE_SOURCES != null, "this branch has no NeoForge adapter");
        // The toml spec type has two spellings across the matrix: NeoForge names it ModConfigSpec, and the 1.20.1
        // Forge 47 line names the same class ForgeConfigSpec. The invariant is "one owner per side", which is what
        // the assertion below states, so the owner is looked up under either spelling instead of one line's name.
        List<String> specOwners = java.util.stream.Stream.concat(
                        violations(NEOFORGE_SOURCES, "new ModConfigSpec.Builder()").stream(),
                        violations(NEOFORGE_SOURCES, "new ForgeConfigSpec.Builder()").stream())
                .distinct()
                .map(owner -> owner.replace('\\', '/'))
                .sorted()
                .toList();
        String bootstrap = read(NEOFORGE_SOURCES.resolve(
                "com/rheinmetal/tianshu/neoforge/TianshuNeoForge.java"
        ));

        assertTrue(specOwners.equals(List.of(
                        "com/rheinmetal/tianshu/neoforge/config/ClientConfig.java",
                        "com/rheinmetal/tianshu/neoforge/config/ServerActionConfig.java")),
                () -> "client and server toml specs must each have exactly one owner:\n" + String.join("\n", specOwners));
        // Compared as a pairing rather than as one call spelling: the registration API changed at the 1.20.5
        // boundary (a `registerConfig` helper there, `modContainer.addConfig` here), and what this test is about is
        // that each side has exactly one spec owner, not which method the era uses to attach it.
        assertTrue(Pattern.compile("ModConfig\\.Type\\.CLIENT[\\s\\S]{0,80}?ClientConfig\\.SPEC")
                        .matcher(bootstrap).find(),
                () -> "the client spec must be registered as the client config");
        assertTrue(Pattern.compile("ModConfig\\.Type\\.SERVER[\\s\\S]{0,80}?ServerActionConfig\\.SPEC")
                        .matcher(bootstrap).find(),
                () -> "the server spec must be registered as the server config");
        assertTrue(bootstrap.contains("MOD_ID = \"tianshu_ferry\""));
    }

    private static void assertNoConfigurationDependency(String module, String... forbiddenTypes) throws Exception {
        Path moduleRoot = FUNCTION_SOURCES.get(module);
        assertTrue(moduleRoot != null, () -> "unknown feature module: " + module);
        for (String forbiddenType : forbiddenTypes) {
            List<String> violations = violations(moduleRoot, forbiddenType);
            assertTrue(violations.isEmpty(), () -> module + " must not depend on " + forbiddenType + ":\n"
                    + String.join("\n", violations));
        }
    }

    private static Map<String, Path> functionSources() {
        Map<String, Path> roots = new LinkedHashMap<>();
        for (String module : List.of("tianshu-intake", "tianshu-echo", "tianshu-weaving", "tianshu-dubhe")) {
            roots.put(module, REPO_ROOT.resolve(module)
                    .resolve("src/main/java/com/rheinmetal/tianshu"));
        }
        return Map.copyOf(roots);
    }

    private static List<String> violations(Path root, String pattern) {
        if (!Files.isDirectory(root)) {
            return List.of();
        }
        try (var files = Files.walk(root)) {
            return files
                    .filter(path -> Files.isRegularFile(path) && path.toString().endsWith(".java"))
                    .filter(path -> read(path).contains(pattern))
                    .map(path -> root.relativize(path).toString())
                    .sorted()
                    .toList();
        } catch (Exception exception) {
            throw new IllegalStateException("Failed to scan " + root, exception);
        }
    }

    private static String read(Path path) {
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (Exception exception) {
            throw new IllegalStateException("Failed to read " + path, exception);
        }
    }
}
