package com.rheinmetal.tianshu.weaving;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WeavingStorageMigrationTest {

    @TempDir
    Path directory;

    @Test
    void movesTheLegacyLlmDirectoryToWeaving() throws Exception {
        Path model = directory.resolve("llm").resolve("model");
        Files.createDirectories(model);
        Files.writeString(model.resolve("bge-m3.gguf"), "weights");

        WeavingModuleProvider.migrateLegacyDataDirectory(directory);

        assertFalse(Files.exists(directory.resolve("llm")), "the old directory is moved, not copied");
        assertTrue(Files.exists(directory.resolve("weaving").resolve("model").resolve("bge-m3.gguf")),
                "models keep their place under the new name");
    }

    @Test
    void aConflictKeepsTheCurrentDirectoryAndLeavesTheOldOneAlone() throws Exception {
        Files.createDirectories(directory.resolve("llm"));
        Files.createDirectories(directory.resolve("weaving"));
        Files.writeString(directory.resolve("weaving").resolve("keep.txt"), "current");
        Files.writeString(directory.resolve("llm").resolve("old.txt"), "legacy");

        WeavingModuleProvider.migrateLegacyDataDirectory(directory);

        assertTrue(Files.exists(directory.resolve("weaving").resolve("keep.txt")));
        assertTrue(Files.exists(directory.resolve("llm").resolve("old.txt")),
                "a failed move must never delete the old directory");
    }

    @Test
    void movesTheLegacySettingsFileToThePlainName() throws Exception {
        Files.writeString(directory.resolve("module.llm.properties"), "llmEnabled=true");

        WeavingModuleProvider.migrateLegacySettingsFile(directory);

        assertFalse(Files.exists(directory.resolve("module.llm.properties")), "the old file is moved");
        assertTrue(Files.exists(directory.resolve("weaving.properties")), "the profile keeps its keys");
    }

    @Test
    void aConflictLeavesTheLegacySettingsFileAlone() throws Exception {
        Files.writeString(directory.resolve("module.llm.properties"), "old=true");
        Files.writeString(directory.resolve("weaving.properties"), "current=true");

        WeavingModuleProvider.migrateLegacySettingsFile(directory);

        assertTrue(Files.exists(directory.resolve("weaving.properties")));
        assertTrue(Files.exists(directory.resolve("module.llm.properties")),
                "a failed move must never delete the old file");
    }
}