package com.rheinmetal.tianshu.echo.settings;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The rename from {@code tts} to {@code echo} must keep an existing install's data. */
class EchoStorageTest {

    @Test
    void anOlderLayoutIsMovedOntoTheCurrentName(@TempDir Path dir) throws Exception {
        Path legacyFolder = Files.createDirectories(dir.resolve("tts").resolve("model"));
        Files.writeString(legacyFolder.resolve("model.json"), "weights", StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("module.tts.properties"), "enabled=true", StandardCharsets.UTF_8);

        EchoStorage.migrate(dir, null);

        assertFalse(Files.exists(dir.resolve("tts")), "the old folder must not be left behind");
        assertTrue(Files.exists(dir.resolve("echo").resolve("model").resolve("model.json")),
                "downloaded models must move with the folder");
        assertFalse(Files.exists(dir.resolve("module.tts.properties")));
        assertEquals("enabled=true", Files.readString(dir.resolve("echo.properties"), StandardCharsets.UTF_8));
    }

    @Test
    void aSecondCallDoesNothing(@TempDir Path dir) throws Exception {
        Files.createDirectories(dir.resolve("echo"));
        Files.writeString(dir.resolve("echo.properties"), "enabled=false", StandardCharsets.UTF_8);

        EchoStorage.migrate(dir, null);
        EchoStorage.migrate(dir, null);

        assertEquals("enabled=false", Files.readString(dir.resolve("echo.properties"), StandardCharsets.UTF_8));
        assertFalse(Files.exists(dir.resolve("tts")));
    }

    @Test
    void anExistingTargetIsNeverOverwritten(@TempDir Path dir) throws Exception {
        Files.createDirectories(dir.resolve("echo"));
        Files.createDirectories(dir.resolve("tts"));
        Files.writeString(dir.resolve("echo.properties"), "current", StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("module.tts.properties"), "stale", StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("tts").resolve("marker"), "old", StandardCharsets.UTF_8);

        EchoStorage.migrate(dir, null);

        assertEquals("current", Files.readString(dir.resolve("echo.properties"), StandardCharsets.UTF_8),
                "the newer settings win");
        assertTrue(Files.exists(dir.resolve("tts").resolve("marker")),
                "the older folder stays untouched when the new one already exists");
    }

    @Test
    void aFreshInstallNeedsNoMigration(@TempDir Path dir) {
        EchoStorage.migrate(dir, null);

        assertFalse(Files.exists(dir.resolve("echo")), "migration must not create data on its own");
        assertFalse(Files.exists(dir.resolve("echo.properties")));
    }

    @Test
    void aNullDirectoryIsIgnored() {
        EchoStorage.migrate(null, null);
    }

    @Test
    void theConfigUsesTheSameNameForDataAndSettings(@TempDir Path dir) {
        var store = new com.rheinmetal.tianshu.core.config.PropertyModuleConfigStore(
                dir.resolve(EchoStorage.NAME + ".properties"), com.rheinmetal.tianshu.api.LogSink.NOOP);
        EchoConfig config = new EchoConfig(store, dir);

        assertEquals(dir.resolve("echo").toAbsolutePath().normalize(), config.getTtsBasePath());
        assertEquals(dir.resolve("echo").resolve("voices").toAbsolutePath().normalize(),
                config.getVoiceLibraryPath());
    }
}