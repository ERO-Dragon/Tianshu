package com.rheinmetal.tianshu.echo.synthesis.zonos3;

/**
 * The Kaldi mel front end of the speaker encoder.
 *
 * <p>Every constant here is the release's: a Hamming window on frames of {@code frameLengthMs}, the per-frame mean
 * removed, pre-emphasis at 0.97 against the previous sample, a power spectrum, triangular mel filters spanning
 * {@code 20 Hz} to Nyquist, and a log. Changing any of them moves the embedding, which is why this is a transcription
 * rather than "some fbank".</p>
 */
public final class Zonos3Fbank {
    private static final double PRE_EMPHASIS = 0.97;
    private static final double LOW_FREQUENCY = 20.0;
    private static final double MEL_BREAK_FREQUENCY = 700.0;

    private Zonos3Fbank() {
    }

    /**
     * @param samples    mono samples, already scaled by the checkpoint's {@code waveform_scale}
     * @param sampleRate their sample rate
     * @return {@code [frames][melBins]} log mel energies
     */
    public static float[][] mel(
            float[] samples,
            int sampleRate,
            int melBins,
            double frameLengthMs,
            double frameShiftMs
    ) {
        if (samples == null || samples.length == 0) {
            throw new IllegalArgumentException("an empty clip has no mel features");
        }
        int shift = (int) (sampleRate * frameShiftMs * 0.001);
        int size = (int) (sampleRate * frameLengthMs * 0.001);
        if (shift <= 0 || size <= 0) {
            throw new IllegalArgumentException("frame length and shift must cover at least one sample");
        }
        if (samples.length < size) {
            throw new IllegalArgumentException("speaker clip too short: " + samples.length
                    + " samples at " + sampleRate + " Hz (at least " + size + ")");
        }
        int padded = 1;
        while (padded < size) {
            padded <<= 1;
        }
        int frames = 1 + (samples.length - size) / shift;

        double[] window = hamming(size);
        double[] coefficients = melFilterbank(sampleRate, padded, melBins);
        int bins = padded / 2 + 1;

        float[][] features = new float[frames][melBins];
        double[] re = new double[padded];
        double[] im = new double[padded];
        double[] power = new double[bins];
        // The release floors the energy at the float32 epsilon, which is what keeps a silent frame finite.
        double floor = Math.ulp(1.0f);

        for (int frame = 0; frame < frames; frame++) {
            int offset = frame * shift;
            double mean = 0.0;
            for (int index = 0; index < size; index++) {
                mean += samples[offset + index];
            }
            mean /= size;
            double previous = samples[offset] - mean;
            for (int index = 0; index < size; index++) {
                double value = samples[offset + index] - mean;
                double emphasised = value - PRE_EMPHASIS * previous;
                previous = value;
                re[index] = emphasised * window[index];
            }
            for (int index = size; index < padded; index++) {
                re[index] = 0.0;
            }
            java.util.Arrays.fill(im, 0.0);
            transform(re, im);
            for (int bin = 0; bin < bins; bin++) {
                power[bin] = re[bin] * re[bin] + im[bin] * im[bin];
            }
            for (int filter = 0; filter < melBins; filter++) {
                double sum = 0.0;
                int base = filter * bins;
                for (int bin = 0; bin < bins; bin++) {
                    double weight = coefficients[base + bin];
                    if (weight != 0.0) {
                        sum += weight * power[bin];
                    }
                }
                features[frame][filter] = (float) Math.log(Math.max(sum, floor));
            }
        }
        return features;
    }

    private static double[] hamming(int size) {
        // A symmetric window: the release asks for a non-periodic one, so the divisor is size - 1.
        double[] window = new double[size];
        for (int index = 0; index < size; index++) {
            window[index] = 0.54 - 0.46 * Math.cos(2.0 * Math.PI * index / (size - 1));
        }
        return window;
    }

    /**
     * The triangular filters in the mel domain, one row per filter, {@code bins} wide.
     *
     * <p>The last bin (Nyquist) carries no weight: the release's filter width stops one short and pads the row with a
     * zero there.</p>
     */
    private static double[] melFilterbank(int sampleRate, int padded, int melBins) {
        int bins = padded / 2;
        double fftBinWidth = (double) sampleRate / padded;
        double lowMel = melFrequency(LOW_FREQUENCY);
        double highMel = melFrequency(0.5 * sampleRate);
        double delta = (highMel - lowMel) / (melBins + 1);

        double[] mel = new double[bins];
        for (int bin = 0; bin < bins; bin++) {
            mel[bin] = melFrequency(fftBinWidth * bin);
        }
        double[] table = new double[melBins * (bins + 1)];
        for (int filter = 0; filter < melBins; filter++) {
            double left = lowMel + filter * delta;
            double center = lowMel + (filter + 1) * delta;
            double right = lowMel + (filter + 2) * delta;
            for (int bin = 0; bin < bins; bin++) {
                double rising = (mel[bin] - left) / (center - left);
                double falling = (right - mel[bin]) / (right - center);
                double weight = Math.min(rising, falling);
                table[filter * (bins + 1) + bin] = Math.max(0.0, weight);
            }
            table[filter * (bins + 1) + bins] = 0.0;
        }
        return table;
    }

    private static double melFrequency(double hertz) {
        return 1127.0 * Math.log(1.0 + hertz / MEL_BREAK_FREQUENCY);
    }

    /** In-place iterative radix-2 complex FFT; the length is a power of two by construction. */
    private static void transform(double[] re, double[] im) {
        int size = re.length;
        for (int index = 1, reversed = 0; index < size; index++) {
            int bit = size >> 1;
            for (; (reversed & bit) != 0; bit >>= 1) {
                reversed ^= bit;
            }
            reversed ^= bit;
            if (index < reversed) {
                double swap = re[index];
                re[index] = re[reversed];
                re[reversed] = swap;
                swap = im[index];
                im[index] = im[reversed];
                im[reversed] = swap;
            }
        }
        for (int span = 2; span <= size; span <<= 1) {
            double angle = -2.0 * Math.PI / span;
            double stepRe = Math.cos(angle);
            double stepIm = Math.sin(angle);
            for (int start = 0; start < size; start += span) {
                double cos = 1.0;
                double sin = 0.0;
                int half = span >> 1;
                for (int offset = 0; offset < half; offset++) {
                    int even = start + offset;
                    int odd = even + half;
                    double oddRe = re[odd] * cos - im[odd] * sin;
                    double oddIm = re[odd] * sin + im[odd] * cos;
                    re[odd] = re[even] - oddRe;
                    im[odd] = im[even] - oddIm;
                    re[even] += oddRe;
                    im[even] += oddIm;
                    double nextCos = cos * stepRe - sin * stepIm;
                    sin = sin * stepRe + cos * stepIm;
                    cos = nextCos;
                }
            }
        }
    }
}
