package com.rheinmetal.tianshu.echo.synthesis.zonos3;

import java.util.Arrays;

/**
 * The band-limited resampler the speaker encoder expects.
 *
 * <p>It is the Hann-windowed sinc interpolation the release uses, built the same way: a filter kernel whose width
 * follows the cut-off, applied as a strided cross-correlation with the same padding. A cheaper resampler (linear,
 * cubic) audibly changes the embedding, because the speaker encoder reads the mel spectrum and a resampler's passband
 * tilt lands in it.</p>
 */
public final class Zonos3Resampler {
    private static final int LOWPASS_FILTER_WIDTH = 6;
    private static final double ROLLOFF = 0.99;

    private Zonos3Resampler() {
    }

    /**
     * @param samples mono samples
     * @param from    their sample rate
     * @param to      the wanted sample rate
     * @return {@code ceil(samples.length * to / from)} samples
     */
    public static float[] resample(float[] samples, int from, int to) {
        if (from <= 0 || to <= 0) {
            throw new IllegalArgumentException("sample rates must be positive: " + from + " -> " + to);
        }
        if (samples == null) {
            throw new IllegalArgumentException("samples must not be null");
        }
        if (from == to) {
            return Arrays.copyOf(samples, samples.length);
        }
        int divisor = gcd(from, to);
        int up = to / divisor;
        int down = from / divisor;

        double baseFrequency = Math.min(down, up) * ROLLOFF;
        int width = (int) Math.ceil(LOWPASS_FILTER_WIDTH * down / baseFrequency);

        double[] kernel = kernel(down, up, baseFrequency, width);
        int taps = 2 * width + down;

        float[] padded = new float[samples.length + 2 * width + down];
        System.arraycopy(samples, 0, padded, width, samples.length);

        int frames = (padded.length - taps) / down + 1;
        if (frames <= 0) {
            return new float[0];
        }
        float[] out = new float[frames * up];
        for (int frame = 0; frame < frames; frame++) {
            int offset = frame * down;
            for (int phase = 0; phase < up; phase++) {
                double sum = 0.0;
                int base = phase * taps;
                for (int tap = 0; tap < taps; tap++) {
                    double weight = kernel[base + tap];
                    if (weight != 0.0) {
                        sum += weight * padded[offset + tap];
                    }
                }
                out[frame * up + phase] = (float) sum;
            }
        }
        // The release computes the wanted length through a float32 cast before rounding up, which matters at the
        // boundary: a double-precision ceil can be one sample longer than the reference's.
        float ratio = (float) ((long) up * samples.length / (double) down);
        int wanted = (int) Math.ceil(ratio);
        return out.length > wanted ? Arrays.copyOf(out, wanted) : out;
    }

    /** The kernel as a flat {@code [up][taps]} table, in the layout the strided pass reads. */
    private static double[] kernel(int down, int up, double baseFrequency, int width) {
        int taps = 2 * width + down;
        double[] table = new double[up * taps];
        double scale = baseFrequency / down;
        for (int phase = 0; phase < up; phase++) {
            double start = -phase / (double) up;
            for (int tap = 0; tap < taps; tap++) {
                double t = (start + (tap - width) / (double) down) * baseFrequency;
                double clamped = Math.max(-LOWPASS_FILTER_WIDTH, Math.min(LOWPASS_FILTER_WIDTH, t));
                double window = Math.pow(Math.cos(clamped * Math.PI / LOWPASS_FILTER_WIDTH / 2.0), 2.0);
                double angle = clamped * Math.PI;
                double sinc = angle == 0.0 ? 1.0 : Math.sin(angle) / angle;
                table[phase * taps + tap] = sinc * window * scale;
            }
        }
        return table;
    }

    private static int gcd(int left, int right) {
        while (right != 0) {
            int remainder = left % right;
            left = right;
            right = remainder;
        }
        return left;
    }
}
