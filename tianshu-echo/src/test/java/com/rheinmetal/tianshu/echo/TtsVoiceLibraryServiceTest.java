package com.rheinmetal.tianshu.echo;

import com.rheinmetal.tianshu.protocol.runtime.ModuleExecutionAccess;
import com.rheinmetal.tianshu.protocol.runtime.ProtocolExecutorManager;
import com.rheinmetal.tianshu.protocol.runtime.ProtocolTaskHandle;
import com.rheinmetal.tianshu.protocol.runtime.ProtocolTaskSpec;
import com.rheinmetal.tianshu.echo.voice.TtsVoiceRecorder;
import com.rheinmetal.tianshu.testkit.FakeGameEnvironment;
import com.rheinmetal.tianshu.testkit.TestLlmSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
        Path existingPreset = voiceDirectory.resolve("voice-zh-03.wav");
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
                if (!name.startsWith("voice-") || name.equals(existingPreset.getFileName().toString())) continue;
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

    @Test
    void aRecordingPublishedDuringRefreshGetsANewSnapshot() throws Exception {
        TestLlmSupport.FakeConfig config = new TestLlmSupport.FakeConfig(tempDir);
        try (ProtocolExecutorManager executors = new ProtocolExecutorManager(Runnable::run)) {
            TtsVoiceLibraryService service = new TtsVoiceLibraryService(new FakeGameEnvironment(), config, executors);
            CompletableFuture<List<String>> snapshot = new CompletableFuture<>();
            service.refreshVoiceSamplesAsync(() -> {
                try {
                    Files.createFile(config.getVoiceLibraryPath().resolve("recorded.wav"));
                    service.refreshVoiceSamplesAsync(null);
                    service.refreshVoiceSamplesAsync(() -> snapshot.complete(service.voiceSamples()));
                } catch (IOException failure) {
                    snapshot.completeExceptionally(failure);
                }
            });
            assertTrue(snapshot.get(5, TimeUnit.SECONDS).contains("recorded.wav"));
        }
    }

    @Test
    void aCancelledQueueEntryCannotSwallowFutureRefreshesOrTheirCallbacks() throws Exception {
        TestLlmSupport.FakeConfig config = new TestLlmSupport.FakeConfig(tempDir);
        Files.createDirectories(config.getVoiceLibraryPath());
        Files.createFile(config.getVoiceLibraryPath().resolve("recorded.wav"));
        try (ProtocolExecutorManager executors = new ProtocolExecutorManager(Runnable::run)) {
            AtomicReference<ProtocolTaskHandle> delayed = new AtomicReference<>();
            // Hold the initial scan in a cancellable queue. Later scans use the real IO lane.
            ModuleExecutionAccess execution = (ModuleExecutionAccess) Proxy.newProxyInstance(
                    getClass().getClassLoader(), new Class<?>[]{ModuleExecutionAccess.class},
                    (proxy, method, args) -> {
                        if (delayed.get() != null) return method.invoke(executors, args);
                        var handle = executors.schedule((ProtocolTaskSpec) args[0], (Runnable) args[1], Duration.ofDays(1));
                        delayed.set(handle);
                        return handle;
                    });
            TtsVoiceLibraryService service = new TtsVoiceLibraryService(new FakeGameEnvironment(), config, execution);
            CountDownLatch completed = new CountDownLatch(2);
            service.refreshVoiceSamplesAsync(completed::countDown);
            assertTrue(delayed.get().cancel("cancel queued scan"));
            service.refreshVoiceSamplesAsync(completed::countDown);
            assertTrue(completed.await(5, TimeUnit.SECONDS));
            assertTrue(service.voiceSamples().contains("recorded.wav"));
        }
    }

    @Test
    void aRecordingCancelledBeforeItsIoTaskStartsReleasesTheRecorder() throws Exception {
        TestLlmSupport.FakeConfig config = new TestLlmSupport.FakeConfig(tempDir);
        try (ProtocolExecutorManager executors = new ProtocolExecutorManager(Runnable::run)) {
            AtomicReference<ProtocolTaskHandle> delayed = new AtomicReference<>();
            ModuleExecutionAccess execution = (ModuleExecutionAccess) Proxy.newProxyInstance(
                    getClass().getClassLoader(), new Class<?>[]{ModuleExecutionAccess.class},
                    (proxy, method, args) -> {
                        if (args != null && args.length >= 2 && args[0] instanceof ProtocolTaskSpec spec
                                && spec.concurrencyKey().endsWith(":record")) {
                            ProtocolTaskHandle handle = executors.schedule(
                                    spec, (Runnable) args[1], Duration.ofDays(1));
                            delayed.set(handle);
                            return handle;
                        }
                        return method.invoke(executors, args);
                    });
            TtsVoiceLibraryService library = new TtsVoiceLibraryService(
                    new FakeGameEnvironment(), config, execution);
            try (TtsVoiceRecorder recorder = new TtsVoiceRecorder(library.audioTaskExecutor(true))) {
                var recording = recorder.start(config.getVoiceLibraryPath(), 10);

                assertTrue(delayed.get().cancel("cancel queued recording"));
                assertEquals(TtsVoiceRecorder.Result.Status.CANCELLED, recording.get(5, TimeUnit.SECONDS).status());
                assertFalse(recorder.isRecording());
            }
        }
    }

    @Test
    void anOversizedOrForeignFileIsRefusedInsteadOfCopied() throws Exception {
        TestLlmSupport.FakeConfig config = new TestLlmSupport.FakeConfig(tempDir);
        Path voiceDirectory = config.getVoiceLibraryPath();
        Files.createDirectories(voiceDirectory);
        Path oversized = tempDir.resolve("huge.wav");
        try (var channel = java.nio.channels.FileChannel.open(oversized,
                java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.WRITE)) {
            channel.position(64L * 1024 * 1024 + 1);
            channel.write(java.nio.ByteBuffer.wrap(new byte[]{0}));
        }
        Path notAudio = tempDir.resolve("notes.txt");
        Files.writeString(notAudio, "hello");

        try (ProtocolExecutorManager executors = new ProtocolExecutorManager(Runnable::run)) {
            TtsVoiceLibraryService service = new TtsVoiceLibraryService(
                    new FakeGameEnvironment(), config, executors);

            AtomicReference<String> imported = new AtomicReference<>("unset");
            CountDownLatch done = new CountDownLatch(1);
            service.importVoiceSampleAsync(oversized, value -> {
                imported.set(value);
                done.countDown();
            });
            assertTrue(done.await(5, TimeUnit.SECONDS));
            assertEquals("", imported.get(), "a prompt clip two orders of magnitude too big is not a voice sample");
            assertTrue(Files.notExists(voiceDirectory.resolve("huge.wav")));

            CountDownLatch second = new CountDownLatch(1);
            service.importVoiceSampleAsync(notAudio, value -> {
                imported.set(value);
                second.countDown();
            });
            assertTrue(second.await(5, TimeUnit.SECONDS));
            assertEquals("", imported.get());
            assertTrue(Files.notExists(voiceDirectory.resolve("notes.txt")));
        }
    }
}
