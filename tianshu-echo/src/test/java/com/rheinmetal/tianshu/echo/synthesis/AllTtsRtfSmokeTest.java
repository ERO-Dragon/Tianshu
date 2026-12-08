package com.rheinmetal.tianshu.echo.synthesis;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.rheinmetal.tianshu.echo.TtsVoiceSampleResolver;
import com.rheinmetal.tianshu.echo.model.TtsModelInfo;
import com.rheinmetal.tianshu.echo.model.TtsModelSettings;
import com.rheinmetal.tianshu.echo.runtime.TtsPlaybackPolicy;
import com.rheinmetal.tianshu.echo.runtime.TtsRequest;
import com.rheinmetal.tianshu.echo.runtime.TtsRequestSource;
import com.rheinmetal.tianshu.echo.runtime.TtsVoiceProfile;
import com.rheinmetal.tianshu.echo.synthesis.moss.WavWriter;
import com.rheinmetal.tianshu.protocol.Priority;
import com.rheinmetal.tianshu.testkit.FakeGameEnvironment;
import com.rheinmetal.tianshu.testkit.WorkspacePaths;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

/**
 * Opt-in cross-engine RTF benchmark. Run with {@code -Dtianshu.tts.rtf=true}; it iterates the
 * installed catalog models, warms each backend once, then reports three full-synthesis runs.
 */
class AllTtsRtfSmokeTest {
    private static final Path MODEL_BASE = Path.of(System.getProperty("tianshu.tts.modelBase",
            WorkspacePaths.workspaceRoot().resolve("tianshu-adapter/1.21.1-neoforge/run/config/Tianshu/module/tts/model").toString()));
    private static final Path VOICES = Path.of(System.getProperty("tianshu.tts.voices",
            WorkspacePaths.workspaceRoot().resolve("tianshu-adapter/1.21.1-neoforge/run/config/Tianshu/module/tts/voices").toString()));

    @Test
    void benchmarksInstalledTtsModels() throws Exception {
        Assumptions.assumeTrue(Boolean.getBoolean("tianshu.tts.rtf"),
                "Set -Dtianshu.tts.rtf=true to run the real cross-engine RTF benchmark");
        com.rheinmetal.tianshu.foundry.nativelib.NativeLibraryLoader.ensureLoaded();
        FakeGameEnvironment env = new FakeGameEnvironment();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        TtsCodecExecution lane = lane(executor);
        TtsEngineProvider provider = new TtsEngineProvider(env, lane);
        try {
            Path shard = WorkspacePaths.require("tianshu-echo/src/main/lang/zh_cn.json");
            JsonObject texts = JsonParser.parseString(Files.readString(shard)).getAsJsonObject();
            List<String> filter = List.of(System.getProperty("tianshu.tts.models", "").split(","));
            int measured = 0;
            for (TtsModelInfo info : TtsModelInfo.loadCatalog()) {
                if (!filter.contains("") && !filter.contains(info.name)) continue;
                Path dir = MODEL_BASE.resolve(info.name);
                if (TtsModelInfo.ENGINE_POCKET.equals(info.getEngineType())) {
                    dir = Path.of(System.getProperty("tianshu.tts.pocketDir", dir.toString()));
                }
                if (TtsModelInfo.isModelDirectoryComplete(info, dir)) {
                    benchmark(env, provider, info, dir, texts.get(info.getPreviewTextKey()).getAsString());
                    measured++;
                }
            }
            org.junit.jupiter.api.Assertions.assertTrue(measured > 0, "No complete selected TTS models in " + MODEL_BASE);
        } finally {
            provider.shutdown();
            executor.shutdownNow();
        }
    }

    private static void benchmark(FakeGameEnvironment env, TtsEngineProvider provider, TtsModelInfo info, Path dir, String text)
            throws Exception {
        String name = info.name;
        TtsResolvedModel model = new TtsResolvedModel(dir, info, null);
        long loadStart = System.nanoTime();
        TtsEngineProvider.Load load = provider.acquire(new LocalTtsBackendSelection(model), true);
        if (load.outcome() == TtsEngineProvider.Outcome.FAILED) {
            throw new IllegalStateException(name + ": backend initialization failed " + env.errors);
        }
        long loadMillis = (System.nanoTime() - loadStart) / 1_000_000L;
        TtsBackend backend = load.backend();
        TtsVoiceProfile voice = voiceFor(info, dir);

        try {
            backend.preloadVoice(voice);
            int runs = 3;
            List<Long> rtfMillis = new ArrayList<>();
            List<Long> firstMillis = new ArrayList<>();
            List<Long> audioMillis = new ArrayList<>();
            CapturingSink lastSink = null;
            for (int i = 0; i < runs + 1; i++) {
                CapturingSink sink = new CapturingSink();
                lastSink = sink;
                long start = System.nanoTime();
                TtsRequest request = new TtsRequest(
                        "rtf-" + name + "-" + i, "rtf", "rtf", "rtf", text,
                        TtsRequestSource.UNKNOWN, TtsPlaybackPolicy.QUEUE, Priority.NORMAL, voice);
                backend.synthesize(request, sink);
                long elapsed = System.nanoTime() - start;
                if (i == 0) {
                    continue;
                }
                long audio = sink.audioMillis(backend.sampleRate());
                org.junit.jupiter.api.Assertions.assertTrue(audio > 0, name + " delivered no PCM");
                rtfMillis.add(elapsed / 1_000_000L);
                firstMillis.add(sink.firstAudioMillis());
                audioMillis.add(audio);
            }
            System.out.println("TTS_RTF model=" + name
                    + " loadMs=" + loadMillis
                    + " runs=" + runs
                    + " audioMs=" + average(audioMillis)
                    + " firstAudioMs=" + average(firstMillis)
                    + " synthMs=" + average(rtfMillis)
                    + " rtf=" + String.format(java.util.Locale.ROOT, "%.3f",
                    average(rtfMillis) / (double) average(audioMillis)));
            if (lastSink != null && Boolean.getBoolean("tianshu.tts.wavSamples")) {
                Path output = Path.of("..", "build", "rtf-samples", name + ".wav");
                Files.createDirectories(output.getParent());
                WavWriter.writeWaveFile(output, new float[][]{lastSink.pcmSamples()}, backend.sampleRate());
                System.out.println("TTS_RTF sample=" + output.toAbsolutePath());
            }
        } finally {
            provider.shutdown();
        }
    }


    private static TtsVoiceProfile voiceFor(TtsModelInfo info, Path dir) throws java.io.IOException {
        TtsModelSettings settings = TtsModelSettings.load(dir);
        String override = System.getProperty("tianshu.tts.reference", "");
        Path sample = override.isBlank()
                ? TtsVoiceSampleResolver.resolve(info, dir, VOICES, settings.selectedVoiceSample)
                : VOICES.resolve(override).toAbsolutePath();
        return new TtsVoiceProfile("", 1f, settings.speakerId, sample == null ? "" : sample.toString());
    }

    private static long average(List<Long> values) {
        return Math.round(values.stream().mapToLong(Long::longValue).average().orElse(0));
    }

    private static TtsCodecExecution lane(ExecutorService executor) {
        return work -> {
            Future<?> future = executor.submit(work);
            return new TtsCodecExecution.Task() {
                @Override
                public boolean accepted() {
                    return true;
                }

                @Override
                public void cancel(String reason) {
                    future.cancel(true);
                }

                @Override
                public void await(BooleanSupplier cancellationRequested) throws Exception {
                    while (true) {
                        try {
                            future.get(50, TimeUnit.MILLISECONDS);
                            return;
                        } catch (TimeoutException timeout) {
                            if (cancellationRequested.getAsBoolean()) {
                                future.cancel(true);
                            }
                        }
                    }
                }
            };
        };
    }

    private static final class CapturingSink implements TtsAudioSink {
        private final ByteArrayOutputStream pcm = new ByteArrayOutputStream();
        private final long start = System.nanoTime();
        private long firstAudioNanos;

        @Override
        public void accept(byte[] audio) {
            if (audio == null || audio.length == 0) {
                return;
            }
            if (firstAudioNanos == 0) {
                firstAudioNanos = System.nanoTime();
            }
            pcm.writeBytes(audio);
        }

        @Override
        public TtsSynthesisMode preferredSynthesisMode() {
            return TtsSynthesisMode.FULL;
        }

        long audioMillis(int sampleRate) {
            return (pcm.size() / 2L) * 1000L / Math.max(1, sampleRate);
        }

        long firstAudioMillis() {
            return firstAudioNanos == 0 ? 0 : (firstAudioNanos - start) / 1_000_000L;
        }

        float[] pcmSamples() {
            byte[] bytes = pcm.toByteArray();
            float[] samples = new float[bytes.length / 2];
            for (int i = 0; i < samples.length; i++) {
                samples[i] = (short) ((bytes[i * 2] & 0xff) | (bytes[i * 2 + 1] << 8)) / 32768f;
            }
            return samples;
        }
    }
}
