package com.rheinmetal.tianshu.echo.voice;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/** Reads bounded, mono PCM reference audio for the TTS backends. */
public final class TtsReferenceAudioLoader {
    private static final int MAX_REFERENCE_AUDIO_SECONDS = 60;
    private static final long MAX_DECODED_PCM_BYTES = 16L * 1024 * 1024;
    private static final long MAX_FLOAT_BUFFER_PEAK_BYTES = 64L * 1024 * 1024;
    private static final int FLOAT_BUFFER_PEAK_ARRAY_COUNT = 3;
    private static final int MAX_SOURCE_CHANNELS = 32;
    private static final int READ_BUFFER_BYTES = 8192;

    public TtsReferenceAudio loadMono(Path path) throws Exception {
        return loadMono(path, () -> false);
    }

    /** Loads reference audio while allowing the owning synthesis request to stop the read and conversion. */
    public TtsReferenceAudio loadMono(Path path, BooleanSupplier cancellationRequested) throws Exception {
        Objects.requireNonNull(cancellationRequested, "cancellationRequested");
        if (path == null || !Files.isRegularFile(path)) {
            throw new IllegalArgumentException("reference audio file is missing");
        }
        throwIfCancelled(cancellationRequested);
        try (AudioInputStream sourceStream = AudioSystem.getAudioInputStream(path.toFile())) {
            return readMono(sourceStream, cancellationRequested);
        }
    }

    static TtsReferenceAudio readMono(
            AudioInputStream sourceStream,
            BooleanSupplier cancellationRequested
    ) throws Exception {
        Objects.requireNonNull(sourceStream, "sourceStream");
        Objects.requireNonNull(cancellationRequested, "cancellationRequested");
        throwIfCancelled(cancellationRequested);

        AudioFormat sourceFormat = sourceStream.getFormat();
        float sourceSampleRate = sourceFormat.getSampleRate();
        int sampleRate = Math.round(sourceSampleRate);
        int channels = sourceFormat.getChannels();
        if (!Float.isFinite(sourceSampleRate) || sampleRate <= 0 || channels <= 0) {
            throw new IOException("reference audio has an invalid sample rate or channel count");
        }
        if (channels > MAX_SOURCE_CHANNELS) {
            throw new IOException("reference audio has too many channels for TTS");
        }

        int frameSize = Math.multiplyExact(channels, 2);
        AudioFormat pcmFormat = new AudioFormat(
                AudioFormat.Encoding.PCM_SIGNED,
                sourceSampleRate,
                16,
                channels,
                frameSize,
                sourceSampleRate,
                false
        );
        try (AudioInputStream pcmStream = AudioSystem.getAudioInputStream(pcmFormat, sourceStream)) {
            long maxFramesByDuration = (long) sampleRate * MAX_REFERENCE_AUDIO_SECONDS;
            long maxFramesBySize = MAX_DECODED_PCM_BYTES / frameSize;
            long bytesPerFloatSample = (long) Float.BYTES * FLOAT_BUFFER_PEAK_ARRAY_COUNT;
            long maxFramesByFloatBuffers = MAX_FLOAT_BUFFER_PEAK_BYTES / bytesPerFloatSample;
            long maxFrames = Math.min(
                    Math.min(maxFramesByDuration, maxFramesBySize),
                    maxFramesByFloatBuffers
            );
            if (maxFrames <= 0L || maxFrames > Integer.MAX_VALUE) {
                throw new IOException("reference audio limits are invalid for this format");
            }
            String tooLargeMessage = maxFrames == maxFramesByFloatBuffers
                    ? "reference audio exceeds the decoded float-buffer limit"
                    : maxFrames == maxFramesByDuration
                    ? "reference audio exceeds the 60-second limit"
                    : "reference audio exceeds the decoded PCM limit";

            long declaredFrames = pcmStream.getFrameLength();
            if (declaredFrames < 0 && declaredFrames != AudioSystem.NOT_SPECIFIED) {
                throw new IOException("reference audio has an invalid frame count");
            }
            if (declaredFrames != AudioSystem.NOT_SPECIFIED && declaredFrames > maxFrames) {
                throw new IOException(tooLargeMessage);
            }

            int bufferSize = Math.max(READ_BUFFER_BYTES, frameSize);
            bufferSize -= bufferSize % frameSize;
            byte[] pcmBuffer = new byte[bufferSize];
            int framesPerRead = bufferSize / frameSize;
            int initialSamples = declaredFrames == AudioSystem.NOT_SPECIFIED
                    ? Math.min((int) maxFrames, framesPerRead)
                    : Math.min((int) maxFrames, Math.toIntExact(declaredFrames));
            FloatAccumulator samples = new FloatAccumulator(initialSamples, (int) maxFrames);

            while (true) {
                throwIfCancelled(cancellationRequested);
                long framesRemaining = maxFrames - samples.size();
                int framesToRead = (int) Math.min(framesPerRead, framesRemaining + 1L);
                int readLimit = framesToRead * frameSize;
                int bytesRead = pcmStream.read(pcmBuffer, 0, readLimit);
                if (bytesRead < 0) {
                    break;
                }
                if (bytesRead == 0) {
                    throw new IOException("reference audio stream made no read progress");
                }
                if (bytesRead % frameSize != 0) {
                    throw new IOException("reference audio stream returned a partial PCM frame");
                }

                int framesRead = bytesRead / frameSize;
                if (framesRead > framesRemaining) {
                    throw new IOException(tooLargeMessage);
                }
                for (int frame = 0; frame < framesRead; frame++) {
                    if ((frame & 1023) == 0) {
                        throwIfCancelled(cancellationRequested);
                    }
                    float sum = 0.0f;
                    int frameOffset = frame * frameSize;
                    for (int channel = 0; channel < channels; channel++) {
                        int offset = frameOffset + channel * 2;
                        int low = pcmBuffer[offset] & 0xFF;
                        int high = pcmBuffer[offset + 1];
                        short value = (short) ((high << 8) | low);
                        sum += value / 32768.0f;
                    }
                    samples.append(sum / channels);
                }
            }

            throwIfCancelled(cancellationRequested);
            return new TtsReferenceAudio(samples.toArray(), sampleRate);
        }
    }

    private static void throwIfCancelled(BooleanSupplier cancellationRequested) {
        if (cancellationRequested.getAsBoolean()) {
            throw new CancellationException("reference audio loading was cancelled");
        }
    }

    private static final class FloatAccumulator {
        private final int maxSamples;
        private float[] values;
        private int size;

        private FloatAccumulator(int initialCapacity, int maxSamples) {
            this.maxSamples = maxSamples;
            this.values = new float[Math.max(1, Math.min(initialCapacity, maxSamples))];
        }

        private int size() {
            return size;
        }

        private void append(float sample) {
            if (size == maxSamples) {
                throw new IllegalStateException("reference audio sample limit was exceeded");
            }
            if (size == values.length) {
                int nextCapacity = (int) Math.min(maxSamples, Math.max((long) values.length * 2L, size + 1L));
                float[] expanded = new float[nextCapacity];
                System.arraycopy(values, 0, expanded, 0, size);
                values = expanded;
            }
            values[size++] = sample;
        }

        private float[] toArray() {
            float[] result = new float[size];
            System.arraycopy(values, 0, result, 0, size);
            return result;
        }
    }
}
