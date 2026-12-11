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
 * The module's data directory is {@code intake/}, and it used to be {@code asr/}. These checks pin the
 * one-time move: an existing model must follow the new name instead of being left behind.
 */
class IntakeDataDirectoryTest {

    @TempDir
    Path moduleDirectory;

    @Test
    void aLegacyAsrDirectoryMovesIntoPlaceWithItsModels() throws IOException {
        Path model = moduleDirectory.resolve("asr").resolve("model");
        Files.createDirectories(model);
        Files.writeString(model.resolve("model.int8.onnx"), "weights");

        Path resolved = IntakeDataDirectory.resolve(moduleDirectory, LogSink.NOOP);

        assertEquals(moduleDirectory.resolve("intake"), resolved);
        assertEquals("weights", Files.readString(resolved.resolve("model").resolve("model.int8.onnx")));
        assertFalse(Files.exists(moduleDirectory.resolve("asr")));
    }

    @Test
    void anExistingIntakeDirectoryWinsAndTheLegacyOneIsLeftAlone() throws IOException {
        Files.createDirectories(moduleDirectory.resolve("intake").resolve("index"));
        Files.createDirectories(moduleDirectory.resolve("asr").resolve("model"));

        Path resolved = IntakeDataDirectory.resolve(moduleDirectory, LogSink.NOOP);

        assertEquals(moduleDirectory.resolve("intake"), resolved);
        assertTrue(Files.isDirectory(moduleDirectory.resolve("asr")));
    }

    @Test
    void aFreshModuleRootGetsTheNewNameAndNoDirectoryYet() {
        Path resolved = IntakeDataDirectory.resolve(moduleDirectory, LogSink.NOOP);

        assertEquals(moduleDirectory.resolve("intake"), resolved);
        assertFalse(Files.exists(resolved));
    }
}