package com.rheinmetal.tianshu.echo.settings;

import com.rheinmetal.tianshu.api.LogSink;
import com.rheinmetal.tianshu.core.config.PropertyModuleConfigStore;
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
    void anOlderDataDirectoryIsMovedOntoTheCurrentName(@TempDir Path dir) throws Exception {
        Path legacyFolder = Files.createDirectories(dir.resolve("tts").resolve("model"));
        Files.writeString(legacyFolder.resolve("model.json"), "weights", StandardCharsets.UTF_8);

        Path data = EchoStorage.resolveDataDirectory(dir, LogSink.NOOP);

        assertEquals(dir.resolve("echo").toAbsolutePath().normalize(), data);
        assertFalse(Files.exists(dir.resolve("tts")), "the old folder must not be left behind");
        assertTrue(Files.exists(dir.resolve("echo").resolve("model").resolve("model.json")),
                "downloaded models must move with the folder");
    }

    @Test
    void aSecondCallDoesNotTouchTheDirectory(@TempDir Path dir) throws Exception {
        Files.createDirectories(dir.resolve("echo"));
        Files.writeString(dir.resolve("echo").resolve("marker"), "kept", StandardCharsets.UTF_8);

        assertEquals(dir.resolve("echo").toAbsolutePath().normalize(),
                EchoStorage.resolveDataDirectory(dir, LogSink.NOOP));
        assertEquals(dir.resolve("echo").toAbsolutePath().normalize(),
                EchoStorage.resolveDataDirectory(dir, LogSink.NOOP));
        assertEquals("kept", Files.readString(dir.resolve("echo").resolve("marker"), StandardCharsets.UTF_8));
    }

    @Test
    void whenBothFoldersExistTheNewOneWinsAndTheOldOneStays(@TempDir Path dir) throws Exception {
        Files.createDirectories(dir.resolve("echo"));
        Files.createDirectories(dir.resolve("tts"));
        Files.writeString(dir.resolve("tts").resolve("marker"), "old", StandardCharsets.UTF_8);

        assertEquals(dir.resolve("echo").toAbsolutePath().normalize(),
                EchoStorage.resolveDataDirectory(dir, LogSink.NOOP));
        assertTrue(Files.exists(dir.resolve("tts").resolve("marker")),
                "a player who ran two versions keeps both directories");
    }

    @Test
    void aFreshInstallGetsThePathWithoutCreatingAnything(@TempDir Path dir) {
        Path data = EchoStorage.resolveDataDirectory(dir, LogSink.NOOP);

        assertEquals(dir.resolve("echo").toAbsolutePath().normalize(), data);
        assertFalse(Files.exists(data), "resolving a path must not create it");
    }

    @Test
    void anOlderSettingsFileIsMovedOntoTheCurrentName(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("module.tts.properties"), "enabled=true", StandardCharsets.UTF_8);

        EchoStorage.migrateSettings(dir, LogSink.NOOP);

        assertFalse(Files.exists(dir.resolve("module.tts.properties")));
        assertEquals("enabled=true", Files.readString(dir.resolve("echo.properties"), StandardCharsets.UTF_8));
    }

    @Test
    void existingSettingsAreNeverOverwritten(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("echo.properties"), "current", StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("module.tts.properties"), "stale", StandardCharsets.UTF_8);

        EchoStorage.migrateSettings(dir, LogSink.NOOP);

        assertEquals("current", Files.readString(dir.resolve("echo.properties"), StandardCharsets.UTF_8),
                "the newer settings win");
    }

    @Test
    void aFreshInstallHasNoSettingsToMove(@TempDir Path dir) {
        EchoStorage.migrateSettings(dir, LogSink.NOOP);

        assertFalse(Files.exists(dir.resolve("echo.properties")), "migration must not create settings on its own");
    }

    @Test
    void theConfigCarriesTheResolvedDataDirectory(@TempDir Path dir) {
        Path data = EchoStorage.resolveDataDirectory(dir, LogSink.NOOP);
        EchoConfig config = new EchoConfig(
                new PropertyModuleConfigStore(dir.resolve(EchoStorage.NAME + ".properties"), LogSink.NOOP),
                data);

        assertEquals(data.toAbsolutePath().normalize(), config.getTtsBasePath());
        assertEquals(data.resolve("voices").toAbsolutePath().normalize(), config.getVoiceLibraryPath());
    }
}