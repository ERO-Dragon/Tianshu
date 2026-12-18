package com.rheinmetal.tianshu.echo.voice;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.sound.sampled.AudioFileFormat;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CancellationException;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TtsReferenceAudioCheckTest {
    @TempDir
    Path tempDir;

    @Test
    void rejectsDcOffsetsAndNonFiniteInput() {
        float[] samples = new float[16_000];
        Arrays.fill(samples, 0.25f);
        assertEquals(TtsReferenceAudioCheck.Quality.SILENT, TtsReferenceAudioCheck.inspect(samples, 16_000, 60).quality());
        samples[0] = Float.NaN;
        assertEquals(TtsReferenceAudioCheck.Quality.INVALID, TtsReferenceAudioCheck.inspect(samples, 16_000, 60).quality());
    }

    @Test
    void rejectsAQuietOrShortReferenceBeforeSaving() {
        float[] shortSamples = new float[16_000 / 2];
        TtsReferenceAudioCheck.Inspection shortInspection =
                TtsReferenceAudioCheck.inspect(shortSamples, 16_000, 60.0D);
        assertEquals(TtsReferenceAudioCheck.Quality.TOO_SHORT, shortInspection.quality());

        float[] quietSamples = new float[16_000 * 2];
        TtsReferenceAudioCheck.Inspection quietInspection =
                TtsReferenceAudioCheck.inspect(quietSamples, 16_000, 60.0D);
        assertEquals(TtsReferenceAudioCheck.Quality.SILENT, quietInspection.quality());
    }

    @Test
    void rejectsReferenceAboveTheModelLimit() {
        float[] samples = new float[16_000 * 2];
        TtsReferenceAudioCheck.Inspection inspection = TtsReferenceAudioCheck.inspect(samples, 16_000, 1.0D);

        assertEquals(TtsReferenceAudioCheck.Quality.TOO_LONG, inspection.quality());
    }

    @Test
    void inspectsAStandardWavThroughTheSameDecoderUsedBySynthesis() throws Exception {
        Path wav = tempDir.resolve("reference.wav");
        writeWav(wav, signal(16_000 * 2));

        TtsReferenceAudioCheck.Inspection inspection = TtsReferenceAudioCheck.inspect(wav, 60.0D);

        assertTrue(inspection.usable());
        assertEquals(2.0D, inspection.durationSeconds(), 0.01D);
        var overLimit = TtsReferenceAudioCheck.inspect(wav, 1.5);
        assertEquals(TtsReferenceAudioCheck.Quality.TOO_LONG, overLimit.quality());
        assertEquals(2.0D, overLimit.durationSeconds(), 0.01D);
    }

    @Test
    void reportsMissingAndUnsupportedFilesAsInvalid() throws Exception {
        Path unsupported = tempDir.resolve("unsupported.wav");
        Files.write(unsupported, new byte[]{1, 2, 3, 4});

        assertEquals(TtsReferenceAudioCheck.Quality.INVALID,
                TtsReferenceAudioCheck.inspect(tempDir.resolve("missing.wav"), 60.0D).quality());
        assertEquals(TtsReferenceAudioCheck.Quality.INVALID,
                TtsReferenceAudioCheck.inspect(unsupported, 60.0D).quality());
    }

    @Test
    void fileInspectionHonorsCancellation() throws Exception {
        Path wav = tempDir.resolve("reference.wav");
        writeWav(wav, signal(16_000 * 2));
        assertThrows(CancellationException.class,
                () -> TtsReferenceAudioCheck.inspect(wav, 60.0D, () -> true));
    }

    private static float[] signal(int sampleCount) {
        float[] samples = new float[sampleCount];
        for (int index = 0; index < samples.length; index++) {
            samples[index] = (float) Math.sin(index * 0.03D) * 0.1f;
        }
        return samples;
    }

    private static void writeWav(Path path, float[] samples) throws Exception {
        byte[] pcm = new byte[samples.length * 2];
        for (int index = 0; index < samples.length; index++) {
            short value = (short) Math.round(samples[index] * Short.MAX_VALUE);
            pcm[index * 2] = (byte) value;
            pcm[index * 2 + 1] = (byte) (value >>> 8);
        }
        AudioFormat format = new AudioFormat(AudioFormat.Encoding.PCM_SIGNED,
                16_000.0f, 16, 1, 2, 16_000.0f, false);
        try (ByteArrayInputStream bytes = new ByteArrayInputStream(pcm);
             AudioInputStream audio = new AudioInputStream(bytes, format, samples.length)) {
            AudioSystem.write(audio, AudioFileFormat.Type.WAVE, path.toFile());
        }
    }
}
