package com.rheinmetal.tianshu.intake.settings;

import com.rheinmetal.tianshu.api.LogSink;
import com.rheinmetal.tianshu.core.config.PropertyModuleConfigStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** One name for the settings file and the data folder, and nothing to migrate. */
class IntakeStorageTest {

    @Test
    void theDataDirectoryIsTheModuleNameUnderTheKernelRoot(@TempDir Path dir) {
        assertEquals(dir.toAbsolutePath().normalize().resolve("intake"), IntakeStorage.dataDirectory(dir));
    }

    @Test
    void resolvingTheDirectoryDoesNotCreateIt(@TempDir Path dir) {
        Path data = IntakeStorage.dataDirectory(dir);

        assertFalse(Files.exists(data), "asking for the path must not create a folder");
    }

    @Test
    void theConfigCarriesTheResolvedDataDirectory(@TempDir Path dir) {
        Path data = IntakeStorage.dataDirectory(dir);
        IntakeConfig config = new IntakeConfig(
                new PropertyModuleConfigStore(dir.resolve(IntakeStorage.NAME + ".properties"), LogSink.NOOP),
                data,
                () -> "zh_cn");

        assertEquals(data, config.getAsrBasePath());
    }
}