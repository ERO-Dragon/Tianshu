package com.rheinmetal.tianshu.mc.mixin;

import com.rheinmetal.tianshu.mc.SharedSources;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The mixin package may hold mixins and nothing else.
 *
 * <p>Mixin owns the configured package: any class in it is treated as a mixin, and a plain class there cannot be
 * loaded or referenced directly at runtime. A helper interface declared next to the mixins therefore compiles, passes
 * every unit test, and then fails on the first client start with "is in a defined mixin package and cannot be
 * referenced directly" — which is exactly what this test was written after. Contracts the mixins implement live in
 * {@code host}; this checks that every file in the package is declared in the config, so a stray class cannot hide.</p>
 */
final class MixinPackageBoundaryTest {

    private static final Path MIXIN_DIR = SharedSources.layer("src/main/java/com/rheinmetal/tianshu/mc/mixin");
    private static final Path CONFIG = SharedSources.layer("src/main/resources/tianshu.mixins.json");

    @Test
    void everyClassInTheMixinPackageIsADeclaredMixin() throws Exception {
        Set<String> files = new LinkedHashSet<>();
        try (Stream<Path> paths = Files.list(MIXIN_DIR)) {
            paths.filter(path -> path.toString().endsWith(".java"))
                    .forEach(path -> files.add(path.getFileName().toString().replace(".java", "")));
        }
        assertFalse(files.isEmpty(), "the mixin package must contain configured mixins");

        String config = Files.readString(CONFIG, StandardCharsets.UTF_8);
        for (String name : files) {
            assertTrue(config.contains("\"" + name + "\""),
                    name + " sits in the mixin package but is not declared in tianshu.mixins.json;"
                            + " a plain class there cannot be referenced at runtime");
        }
        assertEquals(files.size(), countDeclared(config),
                "the config must not declare a class the package does not contain");
    }

    @Test
    void playerLoginCacheContractLivesOutsideTheMixinPackage() throws Exception {
        Path hostContract = SharedSources.layer(
                "src/main/java/com/rheinmetal/tianshu/mc/host/PlayerLoginCache.java");
        Path playerListMixin = MIXIN_DIR.resolve("PlayerListMixin.java");

        assertTrue(Files.exists(hostContract), "the login-cache contract must be loadable outside the mixin package");
        assertTrue(Files.readString(playerListMixin, StandardCharsets.UTF_8)
                .contains("implements PlayerLoginCache"));
        assertTrue(Files.readString(CONFIG, StandardCharsets.UTF_8).contains("\"PlayerListMixin\""));
    }

    private static int countDeclared(String config) {
        Set<String> declared = new LinkedHashSet<>();
        for (String entry : config.split("\"")) {
            if (entry.matches("[A-Z][A-Za-z0-9]*Mixin")) {
                declared.add(entry);
            }
        }
        return declared.size();
    }
}
