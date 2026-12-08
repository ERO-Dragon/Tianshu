package com.rheinmetal.tianshu.echo;

import com.rheinmetal.tianshu.testkit.FakeGameEnvironment;
import com.rheinmetal.tianshu.testkit.TestLlmSupport;
import com.rheinmetal.tianshu.protocol.runtime.ProtocolExecutorManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class TtsVoiceLibraryServiceTest {
    @TempDir
    Path tempDir;

    @Test
    void freshPocketInstallResolvesDefaultBeforeLibraryScanAndHonorsExplicitSelection() throws Exception {
        var info = com.rheinmetal.tianshu.echo.model.TtsModelInfo.findByName("PocketTTS-ZH-6L-ONNX");
        Path library = tempDir.resolve("voices");
        Path model = tempDir.resolve("model");
        Path reference = TtsVoiceSampleResolver.resolve(info, model, library, "");
        assertEquals(library.resolve(info.bundledVoiceSample), reference);
        assertTrue(Files.size(reference) > 44);
        Path selected = Files.createFile(library.resolve("selected.wav"));
        assertEquals(selected, TtsVoiceSampleResolver.resolve(info, model, library, "selected.wav"));
        org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException.class,
                () -> BundledVoiceSamples.install(library, "../invalid.wav"));
        org.junit.jupiter.api.Assertions.assertThrows(java.io.FileNotFoundException.class,
                () -> BundledVoiceSamples.install(library, "missing.wav"));
        try (var files = Files.list(library)) {
            assertEquals(2, files.count());
        }
    }

    @Test
    void refreshAndImportUpdateTheCachedVoiceSampleList() throws Exception {
        TestLlmSupport.FakeConfig config = new TestLlmSupport.FakeConfig(tempDir);
        Path voiceDirectory = config.getVoiceLibraryPath();
        Files.createDirectories(voiceDirectory);
        Files.writeString(voiceDirectory.resolve("existing.wav"), "audio");
        Path existingPreset = voiceDirectory.resolve("Edge-zh-CN-XiaoxiaoNeural.wav");
        Files.writeString(existingPreset, "player recording");
        Path importSource = tempDir.resolve("new.wav");
        Files.writeString(importSource, "new audio");

        try (ProtocolExecutorManager executors = new ProtocolExecutorManager(Runnable::run)) {
            TtsVoiceLibraryService service = new TtsVoiceLibraryService(
                    new FakeGameEnvironment(),
                    config,
                    executors
            );

            CountDownLatch refreshed = new CountDownLatch(1);
            service.refreshVoiceSamplesAsync(refreshed::countDown);
            assertTrue(refreshed.await(5, TimeUnit.SECONDS));
            var initial = service.voiceSamples();
            assertTrue(initial.contains("existing.wav"));
            assertEquals("player recording", Files.readString(existingPreset));
            Path source = com.rheinmetal.tianshu.testkit.WorkspacePaths.require(
                    "tianshu-echo/src/main/resources/com/rheinmetal/tianshu/echo/voices");
            try (var files = Files.list(source)) {
                List<String> packaged = files.map(path -> path.getFileName().toString())
                        .filter(name -> name.endsWith(".wav")).toList();
                assertEquals(packaged.stream().sorted().toList(), Files.readAllLines(source.resolve("samples.list")).stream().sorted().toList());
                assertTrue(initial.containsAll(packaged));
                assertEquals(packaged.size() + 1, initial.size());
            }
            for (String name : initial) {
                if (!name.startsWith("Edge-") || name.equals(existingPreset.getFileName().toString())) continue;
                try (var audio = javax.sound.sampled.AudioSystem.getAudioInputStream(voiceDirectory.resolve(name).toFile())) {
                    assertEquals(24_000f, audio.getFormat().getSampleRate());
                    assertEquals(16, audio.getFormat().getSampleSizeInBits());
                    assertEquals(1, audio.getFormat().getChannels());
                    assertTrue(audio.getFrameLength() > 24_000, name);
                }
            }

            AtomicReference<String> imported = new AtomicReference<>();
            CountDownLatch importCompleted = new CountDownLatch(1);
            service.importVoiceSampleAsync(importSource, value -> {
                imported.set(value);
                importCompleted.countDown();
            });

            assertTrue(importCompleted.await(5, TimeUnit.SECONDS));
            assertEquals("new.wav", imported.get());
            assertEquals(initial.size() + 1, service.voiceSamples().size());
            assertTrue(service.voiceSamples().containsAll(initial));
            assertTrue(service.voiceSamples().contains("new.wav"));
            assertTrue(Files.isRegularFile(voiceDirectory.resolve("new.wav")));
        }
    }
}
