package com.rheinmetal.tianshu.echo.synthesis.zonos3;

import ai.onnxruntime.OrtException;
import com.google.gson.JsonParser;
import com.rheinmetal.tianshu.echo.model.TtsModelInfo;
import com.rheinmetal.tianshu.echo.synthesis.TtsSynthesisMode;
import com.rheinmetal.tianshu.testkit.WorkspacePaths;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Opt-in end-to-end comparison using the release graphs and the catalog's default speaker. */
class Zonos3StreamingSmokeTest {
    private static final long SEED = 1234L;
    private static final double MIN_SNR_DB = 80.0;
    private static final double MAX_PEAK_ERROR = 1.0e-4;

    @Test
    void streamsBeforeGenerationEndsAndMatchesWholeAudioAfterCancellation() throws Exception {
        Zonos3ModelFiles files = Zonos3Fixtures.modelFiles();
        assumeTrue(files != null, "set ZONOS3_MODEL to the release directory to synthesize");
        Zonos3Config config = Zonos3Fixtures.config(files);
        Zonos3Tokenizer tokenizer = Zonos3Tokenizer.load(files.tokenizer());
        Zonos3Steering steering = Zonos3Steering.load(config,
                files.steering(Zonos3ModelFiles.STEERING_CONTROLS),
                files.steering(Zonos3ModelFiles.STEERING_DIRECTIONS),
                config.samplingRate() / (double) config.codec().hop());

        try (Zonos3ModelRuntime runtime = Zonos3ModelRuntime.open(files, 4);
             Zonos3Synthesizer synth = new Zonos3Synthesizer(runtime, config, tokenizer, steering)) {
            assumeTrue(synth.supportsStreaming(), "the installed codec only supports whole utterances");
            Zonos3Synthesizer.Request request = preview(files);

            // The first callback must run while the generator still has work to cancel. This also
            // warms the sessions and leaves a partial stream whose state the retry must discard.
            List<float[]> partial = new ArrayList<>();
            Zonos3GenerationCancelledException stopped = assertThrows(Zonos3GenerationCancelledException.class,
                    () -> synth.synthesize(request, () -> !partial.isEmpty(), TtsSynthesisMode.STREAMING, partial::add));
            assertEquals(1, partial.size(), "cancellation must suppress all further chunks, including the tail");
            assertTrue(partial.get(0).length > 0);

            Take streamed = capture(synth, request, TtsSynthesisMode.STREAMING);
            Take full = capture(synth, request, TtsSynthesisMode.FULL);
            assertEquals(1, full.chunks());
            assertTrue(streamed.chunks() > 1, "expected multiple PCM chunks within one sentence");
            assertTrue(stopped.generatedFrames() > 0 && stopped.generatedFrames() < full.summary().frames(),
                    "first audio must be available before all the speech frames have been generated");
            assertEquals(full.summary().frames(), streamed.summary().frames());
            assertEquals(full.summary().ignoredControls(), streamed.summary().ignoredControls());
            assertEquals((long) full.summary().frames() * config.codec().hop(), full.pcm().length);
            assertEquals(full.pcm().length, streamed.pcm().length, "the final chunk must be flushed exactly once");
            assertWaveformParity(full.pcm(), streamed.pcm());
        }
    }

    private static Zonos3Synthesizer.Request preview(Zonos3ModelFiles files) throws IOException {
        TtsModelInfo model = TtsModelInfo.loadCatalog().stream()
                .filter(TtsModelInfo::isZonos3).findFirst().orElseThrow();
        Path shard = WorkspacePaths.require("tianshu-echo/src/main/lang/en_us.json");
        String text = JsonParser.parseString(Files.readString(shard, StandardCharsets.UTF_8)).getAsJsonObject()
                .get(model.getPreviewTextKey()).getAsString();
        Zonos3Voices voices = Zonos3Voices.load(
                files.voices(Zonos3ModelFiles.VOICES_INDEX), files.voices(Zonos3ModelFiles.VOICES_TENSORS));
        Zonos3Voices.Voice voice = voices.find(model.defaultVoiceId);
        assertNotNull(voice, "the release must include the default voice from the catalog");
        return new Zonos3Synthesizer.Request(text, voice.embedding(), Map.of(), 1.0, SEED, 0, voice.codes());
    }

    private record Take(Zonos3Synthesizer.Summary summary, int chunks, float[] pcm) {
    }

    private record Chunk(long receivedNanos, float[] pcm) {
    }

    private static Take capture(Zonos3Synthesizer synth, Zonos3Synthesizer.Request request, TtsSynthesisMode mode)
            throws OrtException {
        List<Chunk> chunks = new ArrayList<>();
        long start = System.nanoTime();
        Zonos3Synthesizer.Summary summary = synth.synthesize(request, () -> false, mode,
                pcm -> chunks.add(new Chunk(System.nanoTime(), pcm.clone())));
        long elapsed = System.nanoTime() - start;
        assertFalse(chunks.isEmpty(), mode + " produced no audio");
        float[] waveform = new float[chunks.stream().mapToInt(chunk -> chunk.pcm().length).sum()];
        int offset = 0;
        for (Chunk chunk : chunks) {
            assertTrue(chunk.pcm().length > 0, mode + " emitted an empty chunk");
            System.arraycopy(chunk.pcm(), 0, waveform, offset, chunk.pcm().length);
            offset += chunk.pcm().length;
        }
        // Timings depend on host load. The cancellation check above enforces early delivery independently.
        double seconds = waveform.length / (double) synth.sampleRate();
        System.out.printf(Locale.ROOT, "ZONOS3 %s chunks=%d frames=%d samples=%d audio=%.3fs firstPcm=%.1fms rtf=%.3f%n",
                mode, chunks.size(), summary.frames(), waveform.length, seconds,
                (chunks.get(0).receivedNanos() - start) / 1e6, elapsed / 1e9 / seconds);
        return new Take(summary, chunks.size(), waveform);
    }

    private static void assertWaveformParity(float[] full, float[] streamed) {
        double energy = 0.0;
        double error = 0.0;
        for (int i = 0; i < full.length; i++) {
            double delta = (double) full[i] - streamed[i];
            energy += (double) full[i] * full[i];
            error += delta * delta;
        }
        assertTrue(Double.isFinite(energy) && Math.sqrt(energy / full.length) > 1.0e-3,
                "the reference audio must be finite and audible");
        double snr = 10.0 * Math.log10(energy / error);
        Zonos3Fixtures.Worst peak = Zonos3Fixtures.worst(full, streamed);
        System.out.printf(Locale.ROOT, "ZONOS3 stream vs full snr=%.2fdB %s%n", snr, peak);
        assertTrue(snr >= MIN_SNR_DB, "streaming SNR was " + snr + " dB");
        assertTrue(peak.difference() <= MAX_PEAK_ERROR, "a local artifact exceeded tolerance: " + peak);
    }
}
