package com.rheinmetal.tianshu.echo.synthesis.zonos3;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;

import java.nio.FloatBuffer;
import java.util.Arrays;
import java.util.Map;

/**
 * Turns a reference clip into the speaker row the language model conditions on.
 *
 * <p>The pipeline is the release's: mix to mono, resample to the encoder's rate, scale, mel features, remove each
 * filter's average over time, then one pass through the MECT graph. The result is the raw (unnormalised) embedding,
 * so any comparison with the reference must be made before any normalisation of its own.</p>
 */
public final class Zonos3SpeakerEncoder {
    private static final String FEATURES = "feats";
    private static final String EMBEDDING = "embedding";

    private final Zonos3ModelRuntime runtime;
    private final Zonos3Config.Speaker spec;

    public Zonos3SpeakerEncoder(Zonos3ModelRuntime runtime, Zonos3Config config) {
        this.runtime = runtime;
        this.spec = config.speaker();
    }

    public int dimension() {
        return spec.embeddingDimension();
    }

    /**
     * @param samples mono PCM in {@code [-1, 1]}
     * @param sampleRate the rate of {@code samples}
     * @return the speaker vector, {@code dimension()} values
     */
    public float[] embed(float[] samples, int sampleRate) throws OrtException {
        if (samples == null || samples.length == 0) {
            throw new IllegalArgumentException("a speaker clip must not be empty");
        }
        if (sampleRate <= 0) {
            throw new IllegalArgumentException("a speaker clip needs a positive sample rate: " + sampleRate);
        }
        for (float sample : samples) {
            if (!Float.isFinite(sample)) {
                throw new IllegalArgumentException("the speaker clip holds a non-finite sample");
            }
        }
        float[] resampled = Zonos3Resampler.resample(samples, sampleRate, spec.sampleRate());
        int limit = (int) (spec.maxSeconds() * spec.sampleRate());
        if (resampled.length > limit) {
            resampled = Arrays.copyOf(resampled, limit);
        }
        float[] scaled = new float[resampled.length];
        for (int index = 0; index < resampled.length; index++) {
            scaled[index] = (float) (resampled[index] * spec.waveformScale());
        }
        float[][] features = Zonos3Fbank.mel(scaled, spec.sampleRate(), spec.melBins(),
                spec.frameLengthMs(), spec.frameShiftMs());
        return run(features);
    }

    /** One forward of {@code [1, mel, frames]}, with each mel filter's mean over time removed first. */
    private float[] run(float[][] features) throws OrtException {
        int frames = features.length;
        int melBins = features[0].length;
        if (melBins != spec.melBins()) {
            throw new IllegalStateException("expected " + spec.melBins() + " mel bins, got " + melBins);
        }
        float[] flat = new float[melBins * frames];
        for (int bin = 0; bin < melBins; bin++) {
            double mean = 0.0;
            for (int frame = 0; frame < frames; frame++) {
                mean += features[frame][bin];
            }
            mean /= frames;
            for (int frame = 0; frame < frames; frame++) {
                flat[bin * frames + frame] = (float) (features[frame][bin] - mean);
            }
        }
        try (OnnxTensor input = OnnxTensor.createTensor(runtime.environment(), FloatBuffer.wrap(flat),
                new long[]{1, melBins, frames})) {
            try (OrtSession.Result result = runtime.session(Zonos3ModelRuntime.Graph.SPEAKER)
                         .run(Map.of(FEATURES, input))) {
                Object value = result.get(EMBEDDING).orElseThrow(
                        () -> new IllegalStateException("the speaker graph returned no embedding"));
                if (!(value instanceof OnnxTensor tensor)) {
                    throw new IllegalStateException("the speaker graph produced " + value + " instead of a tensor");
                }
                FloatBuffer buffer = tensor.getFloatBuffer();
                float[] embedding = new float[buffer.remaining()];
                buffer.get(embedding);
                if (embedding.length != dimension()) {
                    throw new IllegalStateException("the speaker graph returned " + embedding.length
                            + " values, the checkpoint declares " + dimension());
                }
                for (float component : embedding) {
                    if (!Float.isFinite(component)) {
                        throw new IllegalStateException("the speaker graph produced a non-finite value");
                    }
                }
                return embedding;
            }
        }
    }
}
