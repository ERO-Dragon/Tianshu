package com.rheinmetal.tianshu.echo.synthesis;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Streaming waveform-similarity overlap-add for mono speech. All positions are in samples. */
final class SpeechTempo {
    private final double speed;
    private final int hop;
    private final int search;
    private final float[] input;
    private final float[] overlap;
    private int buffered;
    private long firstSample;
    private long emitted;

    SpeechTempo(int sampleRate, float speed) {
        this.speed = speed;
        hop = Math.max(1, sampleRate / 50); // 20 ms synthesis hop, 40 ms analysis window
        search = Math.max(1, hop / 2);
        input = new float[4 * hop + (int) Math.ceil(speed * hop)];
        overlap = new float[hop];
    }

    void write(float[] samples, Consumer<float[]> output, BooleanSupplier cancelled) {
        int offset = 0;
        while (offset < samples.length && !cancelled.getAsBoolean()) {
            int count = Math.min(samples.length - offset, input.length - buffered);
            System.arraycopy(samples, offset, input, buffered, count);
            offset += count;
            buffered += count;
            drain(false, output, cancelled);
        }
    }

    void finish(Consumer<float[]> output, BooleanSupplier cancelled) {
        drain(true, output, cancelled);
    }

    private void drain(boolean end, Consumer<float[]> output, BooleanSupplier cancelled) {
        long target = Math.round((firstSample + buffered) / speed);
        int expected = expectedOffset();
        while (emitted < target && !cancelled.getAsBoolean()) {
            if (!end && (expected + search + 2 * hop > buffered || target - emitted < hop)) break;
            int count = (int) Math.min(hop, target - emitted);
            // At EOF allow a partial window. Zero padding the tail leaves the duration exact.
            int start = alignedStart(expected);
            float[] frame = new float[count];
            for (int i = 0; i < count; i++) {
                float value = sample(start + i);
                frame[i] = emitted == 0 ? value : overlap[i] + (value - overlap[i]) * i / hop;
            }
            for (int i = 0; i < hop; i++) overlap[i] = sample(start + hop + i);
            output.accept(frame);
            emitted += count;
            expected = expectedOffset();
        }
        int discard = Math.min(buffered, Math.max(0, expected - search));
        System.arraycopy(input, discard, input, 0, buffered - discard);
        firstSample += discard;
        buffered -= discard;
    }

    private int expectedOffset() {
        return (int) (Math.round(emitted * speed) - firstSample);
    }

    private float sample(int offset) {
        return offset < buffered ? input[offset] : 0f;
    }

    private int alignedStart(int expected) {
        int center = Math.min(expected, Math.max(0, buffered - hop));
        if (emitted == 0) return center;
        int first = Math.max(0, center - search);
        int last = Math.min(center + search, Math.max(0, buffered - hop));
        int best = center;
        double bestScore = Double.NEGATIVE_INFINITY;
        // Search every offset, evaluating correlation on a decimated window to bound CPU cost.
        for (int offset = first; offset <= last; offset++) {
            double dot = 0;
            double energy = 0;
            for (int i = 0; i < hop; i += 4) {
                double x = sample(offset + i);
                dot += overlap[i] * x;
                energy += x * x;
            }
            double score = energy > 0 ? dot / Math.sqrt(energy) : 0;
            if (score > bestScore || (score == bestScore && Math.abs(offset - center) < Math.abs(best - center))) {
                bestScore = score;
                best = offset;
            }
        }
        return best;
    }
}
