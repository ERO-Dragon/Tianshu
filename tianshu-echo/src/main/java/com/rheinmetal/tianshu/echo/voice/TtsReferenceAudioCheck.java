package com.rheinmetal.tianshu.echo.voice;

import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.UnsupportedAudioFileException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/** Applies the same duration and signal checks to imported clips, recordings and inline PCM. */
public final class TtsReferenceAudioCheck {
    private static final double MINIMUM_SECONDS = 1.0;
    private static final double SILENT_RMS = 1.0e-3;

    private TtsReferenceAudioCheck() {
    }

    public enum Quality {
        USABLE, TOO_SHORT, SILENT, TOO_LONG, INVALID
    }

    public record Inspection(double durationSeconds, Quality quality) {
        public boolean usable() {
            return quality == Quality.USABLE;
        }
    }

    public static Inspection inspect(Path path, double maxSeconds) {
        return inspect(path, maxSeconds, () -> false);
    }

    public static Inspection inspect(Path path, double maxSeconds, BooleanSupplier cancelled) {
        throwIfCancelled(cancelled);
        if (path == null || !Files.isRegularFile(path) || !validMaximum(maxSeconds)) {
            return invalid();
        }
        try (AudioInputStream source = AudioSystem.getAudioInputStream(path.toFile())) {
            // Known-length WAVs can exceed the loader's allocation limits. Preserve the actual
            // duration for the panel before requesting any decoded buffers.
            long frames = source.getFrameLength();
            float frameRate = source.getFormat().getFrameRate();
            if (frames > 0 && Float.isFinite(frameRate) && frameRate > 0) {
                double duration = frames / (double) frameRate;
                if (duration > maxSeconds) {
                    return new Inspection(duration, Quality.TOO_LONG);
                }
            }
            TtsReferenceAudio audio = TtsReferenceAudioLoader.readMono(source,
                    () -> cancelled.getAsBoolean() || Thread.currentThread().isInterrupted());
            return inspect(audio.samples(), audio.sampleRate(), maxSeconds, cancelled);
        } catch (UnsupportedAudioFileException | IOException | IllegalArgumentException | SecurityException failure) {
            return invalid();
        }
    }

    public static Inspection inspect(float[] samples, int sampleRate, double maxSeconds) {
        return inspect(samples, sampleRate, maxSeconds, () -> false);
    }

    public static Inspection inspect(float[] samples, int sampleRate, double maxSeconds, BooleanSupplier cancelled) {
        throwIfCancelled(cancelled);
        if (samples == null || samples.length == 0 || sampleRate <= 0 || !validMaximum(maxSeconds)) {
            return invalid();
        }
        double duration = (double) samples.length / sampleRate;
        if (duration > maxSeconds) {
            return new Inspection(duration, Quality.TOO_LONG);
        }
        if (duration < MINIMUM_SECONDS) {
            return new Inspection(duration, Quality.TOO_SHORT);
        }

        // Remove DC from the RMS measurement so an offset on a silent microphone cannot pass.
        double sum = 0;
        double squares = 0;
        for (int index = 0; index < samples.length; index++) {
            if ((index & 4095) == 0) {
                throwIfCancelled(cancelled);
            }
            double sample = samples[index];
            if (!Double.isFinite(sample)) {
                return new Inspection(duration, Quality.INVALID);
            }
            sum += sample;
            squares += sample * sample;
        }
        double mean = sum / samples.length;
        double variance = squares / samples.length - mean * mean;
        return new Inspection(duration, variance < SILENT_RMS * SILENT_RMS ? Quality.SILENT : Quality.USABLE);
    }

    static boolean validMaximum(double maxSeconds) {
        return Double.isFinite(maxSeconds) && maxSeconds >= MINIMUM_SECONDS
                && maxSeconds <= TtsReferenceAudioLoader.MAX_REFERENCE_AUDIO_SECONDS;
    }

    static Inspection invalid() {
        return new Inspection(0, Quality.INVALID);
    }

    private static void throwIfCancelled(BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) {
            throw new CancellationException("reference audio inspection was cancelled");
        }
    }
}
