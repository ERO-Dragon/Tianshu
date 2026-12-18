package com.rheinmetal.tianshu.echo.synthesis.zonos3;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;

import java.nio.FloatBuffer;
import java.nio.LongBuffer;
import java.util.Map;

/**
 * Turns sampled codes into PCM.
 *
 * <p>The vocoder takes the whole utterance at once ({@code codes} shaped {@code [1, codebooks, frames]}), so this is
 * called once per sentence rather than per frame. The graph is the released fp32 one, which makes its output a
 * deterministic function of the codes — the property the Java port is checked against.</p>
 */
public final class Zonos3Codec {
    private static final String INPUT = "codes";

    private final Zonos3ModelRuntime runtime;
    private final Zonos3Config config;

    public Zonos3Codec(Zonos3ModelRuntime runtime, Zonos3Config config) {
        this.runtime = runtime;
        this.config = config;
    }

    public int sampleRate() {
        return config.samplingRate();
    }

    /**
     * @param codes {@code frames} rows of {@code config.lm().codebooks()} codes, as produced by the sampler
     * @return mono PCM in {@code [-1, 1]} at {@link #sampleRate()}
     */
    public float[] decode(int[][] codes) throws OrtException {
        if (codes == null || codes.length == 0) {
            throw new IllegalArgumentException("codes must contain at least one frame");
        }
        int codebooks = config.lm().codebooks();
        int codebookSize = config.codec().codebookSize();
        int frames = codes.length;
        // The graph takes [1, codebooks, frames], so the flat buffer is codebook-major: every codebook's whole
        // timeline first, then the next codebook. Filling it frame-major silently produces a different utterance.
        long[] flat = new long[codebooks * frames];
        for (int frame = 0; frame < frames; frame++) {
            int[] row = codes[frame];
            if (row == null || row.length != codebooks) {
                throw new IllegalArgumentException(
                        "frame " + frame + " has " + (row == null ? 0 : row.length) + " codes, expected " + codebooks);
            }
            for (int book = 0; book < codebooks; book++) {
                int code = row[book];
                if (code < 0 || code >= codebookSize) {
                    throw new IllegalArgumentException(
                            "frame " + frame + " book " + book + " has code " + code + " outside [0, " + codebookSize + ")");
                }
                flat[book * frames + frame] = code;
            }
        }
        try (OnnxTensor input = OnnxTensor.createTensor(
                runtime.environment(), LongBuffer.wrap(flat), new long[]{1, codebooks, frames})) {
            try (OrtSession.Result result = runtime.session(Zonos3ModelRuntime.Graph.CODEC).run(Map.of(INPUT, input))) {
                return flatten(result.get(0));
            }
        }
    }

    private static float[] flatten(Object value) {
        if (!(value instanceof OnnxTensor tensor)) {
            throw new IllegalStateException("codec produced " + value + " instead of a tensor");
        }
        FloatBuffer buffer = tensor.getFloatBuffer();
        float[] audio = new float[buffer.remaining()];
        buffer.get(audio);
        for (float sample : audio) {
            if (!Float.isFinite(sample)) {
                throw new IllegalStateException("codec produced a non-finite sample");
            }
        }
        return audio;
    }
}
