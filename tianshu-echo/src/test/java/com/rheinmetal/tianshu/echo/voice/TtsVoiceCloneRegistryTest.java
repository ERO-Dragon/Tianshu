package com.rheinmetal.tianshu.echo.voice;

import com.rheinmetal.tianshu.api.IGameEnvironment;
import com.rheinmetal.tianshu.testkit.TestLlmSupport;
import com.rheinmetal.tianshu.echo.runtime.TtsControlAction;
import com.rheinmetal.tianshu.echo.runtime.TtsControlResult;
import com.rheinmetal.tianshu.echo.runtime.TtsFailureCode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TtsVoiceCloneRegistryTest {
    @TempDir
    Path tempDir;

    @Test
    void loadCachesReferenceAudioFromVoiceLibrary() throws Exception {
        TestLlmSupport.FakeConfig config = new TestLlmSupport.FakeConfig(tempDir);
        Path voiceDir = config.getVoiceLibraryPath();
        Files.createDirectories(voiceDir);
        writeSineWave(voiceDir.resolve("sample.wav"), 16_000, 160);
        TtsVoiceCloneRegistry registry = new TtsVoiceCloneRegistry(new FakeGameEnvironment(), config);

        TtsControlResult result = registry.load("maid", "module.maid", "sample.wav", "hello");

        assertTrue(result.accepted());
        assertEquals(TtsControlAction.LOAD_VOICE, result.action());
        TtsVoiceCloneProfile profile = registry.resolve("maid").orElseThrow();
        assertEquals("hello", profile.referenceText());
        assertEquals(16_000, profile.referenceAudio().sampleRate());
        assertTrue(profile.referenceAudio().samples().length > 0);
    }

    @Test
    void loadRejectsSampleOutsideVoiceLibrary() throws Exception {
        TestLlmSupport.FakeConfig config = new TestLlmSupport.FakeConfig(tempDir);
        Path external = tempDir.resolve("external.wav");
        writeSineWave(external, 16_000, 160);
        TtsVoiceCloneRegistry registry = new TtsVoiceCloneRegistry(new FakeGameEnvironment(), config);

        TtsControlResult result = registry.load("maid", "module.maid", external.toString(), "hello");

        assertFalse(result.accepted());
        assertTrue(registry.resolve("maid").isEmpty());
    }

    @Test
    void importVoiceStoresUnderOwnerDirectoryAndLoadsProfile() throws Exception {
        TestLlmSupport.FakeConfig config = new TestLlmSupport.FakeConfig(tempDir);
        TtsVoiceCloneRegistry registry = new TtsVoiceCloneRegistry(new FakeGameEnvironment(), config);
        byte[] audio = sineWaveBytes(16_000, 160);

        TtsControlResult result = registry.importVoice(
                "create:wrench",
                "create",
                audio,
                "wrench ready"
        );

        assertTrue(result.accepted());
        assertEquals(TtsControlAction.IMPORT_VOICE, result.action());
        Path ownerDir = config.getVoiceLibraryPath().resolve("create");
        assertTrue(Files.isRegularFile(ownerDir.resolve("create_wrench.wav")));
        TtsVoiceCloneProfile profile = registry.resolve("create:wrench").orElseThrow();
        assertEquals("wrench ready", profile.referenceText());
        assertEquals(ownerDir.resolve("create_wrench.wav").normalize(), profile.samplePath());
    }

    @Test
    void importVoiceRejectsOversizedAudio() {
        TestLlmSupport.FakeConfig config = new TestLlmSupport.FakeConfig(tempDir);
        TtsVoiceCloneRegistry registry = new TtsVoiceCloneRegistry(new FakeGameEnvironment(), config);
        byte[] audio = new byte[TtsVoiceCloneRegistry.maxImportedAudioBytes() + 1];

        TtsControlResult result = registry.importVoice(
                "maid",
                "module.maid",
                audio,
                "hello"
        );

        assertFalse(result.accepted());
        assertTrue(registry.resolve("maid").isEmpty());
    }

    @Test
    void anotherOwnerCannotReplaceExistingVoiceId() throws Exception {
        TestLlmSupport.FakeConfig config = new TestLlmSupport.FakeConfig(tempDir);
        Path voiceDir = config.getVoiceLibraryPath();
        Files.createDirectories(voiceDir);
        writeSineWave(voiceDir.resolve("first.wav"), 16_000, 160);
        writeSineWave(voiceDir.resolve("second.wav"), 16_000, 160);
        TtsVoiceCloneRegistry registry = new TtsVoiceCloneRegistry(new FakeGameEnvironment(), config);

        assertTrue(registry.load("shared", "module.first", "first.wav", "first").accepted());
        TtsControlResult replacement = registry.load("shared", "module.second", "second.wav", "second");

        assertFalse(replacement.accepted());
        TtsVoiceCloneProfile retained = registry.resolve("shared").orElseThrow();
        assertEquals("module.first", retained.ownerModuleId());
        assertEquals("first", retained.referenceText());
    }

    @Test
    void unloadingAVoiceThatWasNeverRegisteredFails() {
        TestLlmSupport.FakeConfig config = new TestLlmSupport.FakeConfig(tempDir);
        TtsVoiceCloneRegistry registry = new TtsVoiceCloneRegistry(new FakeGameEnvironment(), config);

        TtsControlResult result = registry.unload("never-registered", "module.maid");

        assertFalse(result.accepted());
        assertEquals(TtsFailureCode.REQUEST_NOT_FOUND, result.failure().code());
    }

    @Test
    void unloadingAnImportedVoiceDeletesItsAudioFile() throws Exception {
        TestLlmSupport.FakeConfig config = new TestLlmSupport.FakeConfig(tempDir);
        TtsVoiceCloneRegistry registry = new TtsVoiceCloneRegistry(new FakeGameEnvironment(), config);
        assertTrue(registry.importVoice("create:wrench", "create", sineWaveBytes(16_000, 160), "wrench").accepted());
        Path sample = registry.resolve("create:wrench").orElseThrow().samplePath();

        TtsControlResult result = registry.unload("create:wrench", "create");

        assertTrue(result.accepted());
        assertFalse(Files.exists(sample), "an unloaded import must not leave its audio behind");
        assertTrue(registry.resolve("create:wrench").isEmpty());
    }

    @Test
    void reimportingTheSameVoiceReplacesItsFileInsteadOfAddingAnother() throws Exception {
        TestLlmSupport.FakeConfig config = new TestLlmSupport.FakeConfig(tempDir);
        TtsVoiceCloneRegistry registry = new TtsVoiceCloneRegistry(new FakeGameEnvironment(), config);
        assertTrue(registry.importVoice("create:wrench", "create", sineWaveBytes(16_000, 160), "first").accepted());
        Path firstFile = registry.resolve("create:wrench").orElseThrow().samplePath();

        assertTrue(registry.importVoice("create:wrench", "create", sineWaveBytes(16_000, 200), "second").accepted());

        Path ownerDir = config.getVoiceLibraryPath().resolve("create");
        try (var files = Files.list(ownerDir)) {
            assertEquals(1L, files.count(), "a re-import must not accumulate one file per attempt");
        }
        assertEquals(firstFile.normalize(), registry.resolve("create:wrench").orElseThrow().samplePath());
    }

    @Test
    void rejectedReplacementPreservesFileAndProfile() throws Exception {
        var config = new TestLlmSupport.FakeConfig(tempDir);
        var registry = new TtsVoiceCloneRegistry(new FakeGameEnvironment(), config);
        byte[] original = sineWaveBytes(16_000, 160);
        assertTrue(registry.importVoice("sample", "owner", original, "first").accepted());
        var previous = registry.resolve("sample").orElseThrow();

        assertFalse(registry.importVoice("sample", "owner", new byte[]{0}, "second").accepted());

        assertEquals(previous, registry.resolve("sample").orElseThrow());
        assertArrayEquals(original, Files.readAllBytes(previous.samplePath()));
        try (var entries = Files.list(previous.samplePath().getParent())) {
            assertEquals(1, entries.count());
        }
    }

    @Test
    void clearingBorrowedSampleInsideOwnerDirectoryPreservesOriginal() throws Exception {
        var config = new TestLlmSupport.FakeConfig(tempDir);
        var registry = new TtsVoiceCloneRegistry(new FakeGameEnvironment(), config);
        Path sample = Files.createDirectories(config.getVoiceLibraryPath().resolve("owner")).resolve("sample.wav");
        writeSineWave(sample, 16_000, 160);
        assertTrue(registry.load("voice", "owner", sample.toString(), "").accepted());

        assertTrue(registry.clear("owner").accepted());

        assertTrue(Files.isRegularFile(sample));
    }

    @Test
    void replacingOneOfTwoReferencesPreservesTheSharedSampleUntilLastUnload() throws Exception {
        var config = new TestLlmSupport.FakeConfig(tempDir);
        var registry = new TtsVoiceCloneRegistry(new FakeGameEnvironment(), config);
        byte[] original = sineWaveBytes(16_000, 160);
        assertTrue(registry.importVoice("first", "owner", original, "").accepted());
        Path shared = registry.resolve("first").orElseThrow().samplePath();
        assertTrue(registry.load("second", "other", shared.toString(), "").accepted());
        assertTrue(registry.importVoice("first", "owner", sineWaveBytes(16_000, 200), "").accepted());
        assertArrayEquals(original, Files.readAllBytes(shared));
        assertTrue(registry.unload("second", "other").accepted());
        assertFalse(Files.exists(shared));
        assertTrue(registry.resolve("first").isPresent());
    }

    private static void writeSineWave(Path path, int sampleRate, int frames) throws Exception {
        byte[] pcm = sinePcm(frames);
        AudioFormat format = new AudioFormat(AudioFormat.Encoding.PCM_SIGNED, sampleRate, 16, 1, 2, sampleRate, false);
        try (AudioInputStream stream = new AudioInputStream(new ByteArrayInputStream(pcm), format, frames)) {
            AudioSystem.write(stream, javax.sound.sampled.AudioFileFormat.Type.WAVE, path.toFile());
        }
    }

    private static byte[] sineWaveBytes(int sampleRate, int frames) throws Exception {
        byte[] pcm = sinePcm(frames);
        AudioFormat format = new AudioFormat(AudioFormat.Encoding.PCM_SIGNED, sampleRate, 16, 1, 2, sampleRate, false);
        java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
        try (AudioInputStream stream = new AudioInputStream(new ByteArrayInputStream(pcm), format, frames)) {
            AudioSystem.write(stream, javax.sound.sampled.AudioFileFormat.Type.WAVE, output);
        }
        return output.toByteArray();
    }

    private static byte[] sinePcm(int frames) {
        byte[] pcm = new byte[frames * 2];
        for (int i = 0; i < frames; i++) {
            short sample = (short) (Math.sin(i / 8.0D) * 12000.0D);
            pcm[i * 2] = (byte) (sample & 0xFF);
            pcm[i * 2 + 1] = (byte) ((sample >> 8) & 0xFF);
        }
        return pcm;
    }

    private static final class FakeGameEnvironment implements IGameEnvironment {
        @Override public void executeOnMainThread(Runnable task) { task.run(); }
        @Override public Path getGameDirectory() { return Path.of("."); }
        @Override public boolean isClientSide() { return true; }
        @Override public void openFolder(Path dir) {}
        @Override public void info(String msg) {}
        @Override public void warn(String msg) {}
        @Override public void error(String msg, Throwable t) {}
        @Override public com.rheinmetal.tianshu.api.diagnostics.DiagnosticSink diagnostics() { return com.rheinmetal.tianshu.api.diagnostics.DiagnosticSink.NOOP; }
    }
}
