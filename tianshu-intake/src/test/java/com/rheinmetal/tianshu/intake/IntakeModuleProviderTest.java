package com.rheinmetal.tianshu.intake;

import com.rheinmetal.tianshu.api.LogSink;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The settings file is named after the module, so renaming the module must carry an existing file
 * over: otherwise a player's microphone, model choice and enable switch silently become defaults again.
 */
class IntakeModuleProviderTest {

    @TempDir
    Path moduleDirectory;

    @Test
    void theSettingsFileFollowsTheRenamedModule() throws IOException {
        Files.writeString(moduleDirectory.resolve("module.asr.properties"), "enabled=true");

        IntakeModuleProvider.migrateLegacyConfiguration(moduleDirectory, LogSink.NOOP);

        assertEquals("enabled=true", Files.readString(moduleDirectory.resolve("intake.properties")));
        assertFalse(Files.exists(moduleDirectory.resolve("module.asr.properties")));
    }

    @Test
    void anExistingSettingsFileIsNeverOverwrittenByTheLegacyOne() throws IOException {
        Files.writeString(moduleDirectory.resolve("module.asr.properties"), "enabled=false");
        Files.writeString(moduleDirectory.resolve("intake.properties"), "enabled=true");

        IntakeModuleProvider.migrateLegacyConfiguration(moduleDirectory, LogSink.NOOP);

        assertEquals("enabled=true", Files.readString(moduleDirectory.resolve("intake.properties")));
        assertTrue(Files.exists(moduleDirectory.resolve("module.asr.properties")));
    }

    @Test
    void aFileWrittenUnderTheIntermediateIdIsMovedToo() throws IOException {
        Files.writeString(moduleDirectory.resolve("module.intake.properties"), "enabled=true");

        IntakeModuleProvider.migrateLegacyConfiguration(moduleDirectory, LogSink.NOOP);

        assertEquals("enabled=true", Files.readString(moduleDirectory.resolve("intake.properties")));
        assertFalse(Files.exists(moduleDirectory.resolve("module.intake.properties")));
    }

    @Test
    void aFreshInstallHasNothingToMove() {
        IntakeModuleProvider.migrateLegacyConfiguration(moduleDirectory, LogSink.NOOP);

        assertFalse(Files.exists(moduleDirectory.resolve("intake.properties")));
    }
}