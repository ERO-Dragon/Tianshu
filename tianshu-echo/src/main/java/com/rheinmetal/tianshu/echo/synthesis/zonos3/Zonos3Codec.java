package com.rheinmetal.tianshu.echo.synthesis.zonos3;

import ai.onnxruntime.OnnxJavaType;
import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import ai.onnxruntime.TensorInfo;

import java.nio.FloatBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * One FP32 decoder session serves both whole utterances and incremental playback. The latter
 * carries the graph's bounded convolution, attention and synthesis history between calls.
 */
public final class Zonos3Codec {
    private static final String CODES = "codes";
    private static final String OFFSET = "offset";
    private static final String AUDIO = "audio";
    private static final String PAST = "past_";
    private static final String NEXT = "next_";
    /** The waveform head revisits a left guard frame and the pending right edge. */
    private static final int HEAD_HISTORY = 2;

    private final OrtEnvironment environment;
    private final OrtSession session;
    private final Zonos3Config config;
    private final List<Cache> caches;
    private final int hop;

    public Zonos3Codec(Zonos3ModelRuntime runtime, Zonos3Config config) throws OrtException {
        environment = runtime.environment();
        session = runtime.session(Zonos3ModelRuntime.Graph.CODEC);
        this.config = config;
        hop = config.codec().hop();
        caches = cacheLayout(session);
    }

    public boolean supportsStreaming() {
        return !caches.isEmpty();
    }

    public int sampleRate() {
        return config.samplingRate();
    }

    /** One forward with empty history. A standalone decoder has no state inputs. */
    public float[] decode(int[][] codes) throws OrtException {
        try (OrtSession.Result result = run(codes, 0, null, false)) {
            return waveform(result, codes.length);
        }
    }

    public Stream openStream() {
        if (!supportsStreaming()) {
            throw new IllegalStateException("the installed ZONOS3 codec only supports whole utterances");
        }
        return new Stream();
    }

    /** State is local to one utterance. Closing a cancelled stream discards the provisional tail. */
    public final class Stream implements AutoCloseable {
        private OrtSession.Result previous;
        private long offset;
        private float[] tail = new float[0];
        private boolean closed;

        private Stream() {
        }

        public float[] decode(int[][] codes) throws OrtException {
            requireOpen();
            OrtSession.Result next = run(codes, offset, previous, true);
            try {
                int history = (int) Math.min(HEAD_HISTORY, offset);
                float[] pcm = waveform(next, Math.addExact(history, codes.length));
                // Re-decode the last frame with its right context. The guard to its left
                // was already delivered. Only the new rightmost frame remains provisional.
                int start = Math.max(0, history - 1) * hop;
                int end = pcm.length - hop;
                float[] ready = Arrays.copyOfRange(pcm, start, end);
                float[] pending = Arrays.copyOfRange(pcm, end, pcm.length);
                if (previous != null) {
                    previous.close();
                }
                previous = next;
                offset += codes.length;
                tail = pending;
                return ready;
            } finally {
                if (previous != next) {
                    next.close();
                }
            }
        }

        public float[] finish() {
            requireOpen();
            float[] last = tail;
            close();
            return last;
        }

        private void requireOpen() {
            if (closed) {
                throw new IllegalStateException("ZONOS3 codec stream is closed");
            }
        }

        @Override
        public void close() {
            if (!closed) {
                closed = true;
                tail = null;
                if (previous != null) {
                    previous.close();
                    previous = null;
                }
            }
        }
    }

    private OrtSession.Result run(int[][] codes, long offset, OrtSession.Result previous, boolean retainState)
            throws OrtException {
        Map<String, OnnxTensor> feed = new LinkedHashMap<>();
        try (OnnxTensor input = pack(codes)) {
            feed.put(CODES, input);
            if (!supportsStreaming()) {
                return session.run(feed);
            }
            try (OnnxTensor position = OnnxTensor.createTensor(environment, LongBuffer.wrap(new long[]{offset}),
                    new long[]{1})) {
                feed.put(OFFSET, position);
                for (Cache cache : caches) {
                    // Previous outputs are native tensors borrowed for this call, never copied through Java.
                    feed.put(cache.input(), previous == null ? cache.zeros(environment) : tensor(previous, cache.output()));
                }
                return retainState ? session.run(feed) : session.run(feed, Set.of(AUDIO));
            } finally {
                if (previous == null) {
                    for (Cache cache : caches) {
                        OnnxTensor initial = feed.get(cache.input());
                        if (initial != null) {
                            initial.close();
                        }
                    }
                }
            }
        }
    }

    private OnnxTensor pack(int[][] codes) throws OrtException {
        if (codes == null || codes.length == 0) {
            throw new IllegalArgumentException("codes must contain at least one frame");
        }
        int codebooks = config.lm().codebooks();
        int codebookSize = config.codec().codebookSize();
        int frames = codes.length;
        // The graph takes [1, codebooks, frames], with each codebook's entire timeline contiguous.
        long[] flat = new long[Math.multiplyExact(codebooks, frames)];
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
        return OnnxTensor.createTensor(environment, LongBuffer.wrap(flat), new long[]{1, codebooks, frames});
    }

    private float[] waveform(OrtSession.Result result, int frames) {
        OnnxTensor audio = tensor(result, AUDIO);
        int expected = Math.multiplyExact(frames, hop);
        if (!Arrays.equals(audio.getInfo().getShape(), new long[]{1, 1, expected})) {
            throw new IllegalStateException("ZONOS3 codec expected " + expected + " mono samples, received "
                    + Arrays.toString(audio.getInfo().getShape()));
        }
        float[] samples = new float[expected];
        audio.getFloatBuffer().get(samples);
        for (float sample : samples) {
            if (!Float.isFinite(sample)) {
                throw new IllegalStateException("ZONOS3 codec produced a non-finite sample");
            }
        }
        return samples;
    }

    private static OnnxTensor tensor(OrtSession.Result result, String name) {
        if (result.get(name).orElse(null) instanceof OnnxTensor tensor) {
            return tensor;
        }
        throw new IllegalStateException("missing ZONOS3 codec output " + name);
    }

    private record Cache(String input, String output, long[] shape) {
        OnnxTensor zeros(OrtEnvironment environment) throws OrtException {
            long elements = 1;
            for (long dimension : shape) {
                elements = Math.multiplyExact(elements, dimension);
            }
            return OnnxTensor.createTensor(environment, FloatBuffer.allocate(Math.toIntExact(elements)), shape);
        }
    }

    /** State outputs are matched by name, independent of ONNX output order. Dynamic histories start empty. */
    private static List<Cache> cacheLayout(OrtSession session) throws OrtException {
        var inputs = session.getInputInfo();
        var outputs = session.getOutputInfo();
        if (!inputs.containsKey(CODES) || !outputs.containsKey(AUDIO)) {
            throw new IllegalArgumentException("invalid ZONOS3 codec inputs or outputs");
        }
        if (inputs.size() == 1 && outputs.size() == 1) {
            return List.of();
        }
        if (!inputs.containsKey(OFFSET) || !inputs.containsKey("past_head") || outputs.size() != inputs.size() - 1) {
            throw new IllegalArgumentException("incomplete ZONOS3 streaming codec");
        }
        List<Cache> caches = new ArrayList<>();
        for (var entry : inputs.entrySet()) {
            String name = entry.getKey();
            if (name.equals(CODES) || name.equals(OFFSET)) {
                continue;
            }
            if (!name.startsWith(PAST) || !(entry.getValue().getInfo() instanceof TensorInfo input)
                    || input.type != OnnxJavaType.FLOAT) {
                throw new IllegalArgumentException("invalid ZONOS3 cache input " + name);
            }
            String output = NEXT + name.substring(PAST.length());
            if (!outputs.containsKey(output) || !(outputs.get(output).getInfo() instanceof TensorInfo next)
                    || next.type != input.type || !Arrays.equals(input.getShape(), next.getShape())) {
                throw new IllegalArgumentException("incompatible ZONOS3 cache output " + output);
            }
            long[] shape = input.getShape();
            Arrays.setAll(shape, index -> Math.max(0, shape[index]));
            caches.add(new Cache(name, output, shape));
        }
        return List.copyOf(caches);
    }
}
