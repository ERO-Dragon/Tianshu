package com.rheinmetal.tianshu.echo.synthesis.pocket;

import com.rheinmetal.tianshu.echo.voice.TtsReferenceAudioLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.UnsupportedAudioFileException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PocketReferenceAudioTest {
    @TempDir Path temporaryDirectory;

    @Test
    void readsUnsignedEightBitWavThroughSharedReferenceAudioConversion() throws Exception {
        Path wav = writeWav("voice-8bit.wav", eightBitMono(24_000, 12_000),
                new AudioFormat(AudioFormat.Encoding.PCM_UNSIGNED, 24_000, 8, 1, 1, 24_000, false));

        float[] audio = PocketTtsService.readMono24k(wav, () -> false);

        assertEquals(12_000, audio.length);
        assertTrue(maximumMagnitude(audio) > 0.35f);
    }

    @Test
    void readsSignedTwentyFourBitWavThroughSharedReferenceAudioConversion() throws Exception {
        Path wav = writeWav("voice-24bit.wav", twentyFourBitMono(24_000, 12_000),
                new AudioFormat(AudioFormat.Encoding.PCM_SIGNED, 24_000, 24, 1, 3, 24_000, false));

        float[] audio = PocketTtsService.readMono24k(wav, () -> false);

        assertEquals(12_000, audio.length);
        assertTrue(maximumMagnitude(audio) > 0.35f);
    }

    @Test
    void limitsReferenceResamplingInputToThirtySecondsFromTheFirstVoicedWindow() {
        int sampleRate = 48_000;
        float[] audio = new float[sampleRate * 36];
        java.util.Arrays.fill(audio, sampleRate * 4, audio.length, 0.2f);

        float[] prepared = PocketTtsService.prepareReference(audio, sampleRate, () -> false);

        assertEquals(24_000 * 30, prepared.length);
        assertTrue(prepared[1_000] > 0.15f);
    }

    @Test
    void wavLoaderKeepsSpeechAfterLongLeadingSilenceAndTrimsToPocketPromptLimit() throws Exception {
        int sampleRate = 24_000;
        byte[] pcm = delayedSpeechMono(sampleRate, 36, 30);
        Path wav = writeWav("voice-over-limit.wav", pcm,
                new AudioFormat(AudioFormat.Encoding.PCM_SIGNED, sampleRate, 16, 1, 2, sampleRate, false));

        float[] pocketReference = PocketTtsService.readMono24k(wav, () -> false);
        float[] unrestricted = new TtsReferenceAudioLoader().loadMono(wav).samples();

        assertTrue(pocketReference.length > sampleRate * 5);
        assertTrue(pocketReference.length <= sampleRate * 30);
        assertTrue(maximumMagnitude(pocketReference) > 0.3f);
        assertEquals(sampleRate * 36, unrestricted.length);
        assertTrue(maximumMagnitude(unrestricted) > 0.3f);
    }

    @Test
    void wavLoaderChecksCancellationBetweenDecodedReadChunks() throws Exception {
        int sampleRate = 24_000;
        byte[] pcm = delayedSpeechMono(sampleRate, 36, 30);
        Path wav = writeWav("voice-cancelled.wav", pcm,
                new AudioFormat(AudioFormat.Encoding.PCM_SIGNED, sampleRate, 16, 1, 2, sampleRate, false));
        AtomicInteger checks = new AtomicInteger();
        TtsReferenceAudioLoader loader = new TtsReferenceAudioLoader();

        assertThrows(CancellationException.class,
                () -> loader.loadMono(wav, () -> checks.incrementAndGet() >= 3));
        assertTrue(checks.get() >= 3);
    }

    @Test
    void checksCancellationDuringReferenceTrimming() {
        float[] audio = new float[24_000 * 30];
        java.util.Arrays.fill(audio, 0.2f);

        assertThrows(CancellationException.class,
                () -> PocketTtsService.prepareReference(audio, 24_000, () -> true));
    }

    private Path writeWav(String name, byte[] pcm, AudioFormat format)
            throws IOException, UnsupportedAudioFileException {
        Path wav = temporaryDirectory.resolve(name);
        long frames = pcm.length / format.getFrameSize();
        try (AudioInputStream input = new AudioInputStream(new ByteArrayInputStream(pcm), format, frames)) {
            AudioSystem.write(input, javax.sound.sampled.AudioFileFormat.Type.WAVE, wav.toFile());
        }
        return wav;
    }

    private static byte[] eightBitMono(int sampleRate, int sampleCount) {
        byte[] pcm = new byte[sampleCount];
        for (int index = 0; index < sampleCount; index++) {
            double wave = Math.sin(2.0 * Math.PI * 440.0 * index / sampleRate);
            pcm[index] = (byte) Math.round(128.0 + 110.0 * wave);
        }
        return pcm;
    }

    private static byte[] twentyFourBitMono(int sampleRate, int sampleCount) {
        byte[] pcm = new byte[sampleCount * 3];
        for (int index = 0; index < sampleCount; index++) {
            double wave = Math.sin(2.0 * Math.PI * 440.0 * index / sampleRate);
            int sample = (int) Math.round(0.5 * 8_388_607.0 * wave);
            int offset = index * 3;
            pcm[offset] = (byte) sample;
            pcm[offset + 1] = (byte) (sample >>> 8);
            pcm[offset + 2] = (byte) (sample >>> 16);
        }
        return pcm;
    }

    private static byte[] delayedSpeechMono(int sampleRate, int durationSeconds, int speechStartsAtSeconds) {
        int sampleCount = sampleRate * durationSeconds;
        byte[] pcm = new byte[sampleCount * 2];
        int firstSpeechSample = sampleRate * speechStartsAtSeconds;
        for (int sampleIndex = firstSpeechSample; sampleIndex < sampleCount; sampleIndex++) {
            short sample = (short) Math.round(12_000.0 * Math.sin(2.0 * Math.PI * 440.0 * sampleIndex / sampleRate));
            int offset = sampleIndex * 2;
            pcm[offset] = (byte) sample;
            pcm[offset + 1] = (byte) (sample >>> 8);
        }
        return pcm;
    }

    private static float maximumMagnitude(float[] audio) {
        float maximum = 0;
        for (float sample : audio) {
            maximum = Math.max(maximum, Math.abs(sample));
        }
        return maximum;
    }
}
