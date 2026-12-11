package com.rheinmetal.tianshu.echo.settings;

import com.rheinmetal.tianshu.api.LogSink;
import com.rheinmetal.tianshu.core.config.PropertyModuleConfigStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** One name for the settings file and the data folder, and nothing to migrate. */
class EchoStorageTest {

    @Test
    void theDataDirectoryIsTheModuleNameUnderTheKernelRoot(@TempDir Path dir) {
        assertEquals(dir.toAbsolutePath().normalize().resolve("echo"), EchoStorage.dataDirectory(dir));
    }

    @Test
    void resolvingTheDirectoryDoesNotCreateIt(@TempDir Path dir) {
        Path data = EchoStorage.dataDirectory(dir);

        assertFalse(Files.exists(data), "asking for the path must not create a folder");
    }

    @Test
    void theConfigCarriesTheResolvedDataDirectory(@TempDir Path dir) {
        Path data = EchoStorage.dataDirectory(dir);
        EchoConfig config = new EchoConfig(
                new PropertyModuleConfigStore(dir.resolve(EchoStorage.NAME + ".properties"), LogSink.NOOP),
                data);

        assertEquals(data, config.getTtsBasePath());
        assertEquals(data.resolve("voices"), config.getVoiceLibraryPath());
    }
}