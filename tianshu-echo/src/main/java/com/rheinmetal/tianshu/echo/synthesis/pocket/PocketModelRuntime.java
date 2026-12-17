package com.rheinmetal.tianshu.echo.synthesis.pocket;

import ai.onnxruntime.OnnxJavaType;
import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import ai.onnxruntime.TensorInfo;
import com.google.gson.Gson;
import com.google.gson.annotations.SerializedName;
import com.rheinmetal.tianshu.api.IGameEnvironment;
import com.rheinmetal.tianshu.core.runtime.InferenceResourcePolicy;
import com.rheinmetal.tianshu.foundry.nativelib.NativeLibraryLoader;
import com.sentencepiece.SentencePieceProcessor;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.LongBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * ONNX Runtime assembly for the Chinese Pocket-TTS delivery.
 *
 * <p>The four FlowLM/Mimi graphs and the conditioner are owned by one instance; the glue tensors
 * (speaker projection, latent statistics and voice BOS) come from {@code ort_glue.npz}. Prompt
 * post-processing (WAV decode, resample, silence trimming) stays in {@link PocketTtsService}.</p>
 */
final class PocketModelRuntime implements AutoCloseable {
    static final int SAMPLE_RATE = 24_000;
    static final int DIM = 1024;
    static final int LATENT_DIM = 32;
    private record Layout(int layers, int heads, @SerializedName("head_dim") int headDim,
                          @SerializedName("latent_dim") int latentDim, @SerializedName("sample_rate") int sampleRate,
                          int hop, @SerializedName("decoder_state") Map<String, long[]> decoderState) {}
    static final int HEADS = 16;
    static final int HEAD_DIM = 64;
    private static final int MIMI_FRAME_SIZE = 1920;

    private final IGameEnvironment env;
    private final Path modelDir;
    private final int historyFrames;
    private final InferenceResourcePolicy resourcePolicy;
    private final Map<String, OrtSession> sessions = new HashMap<>();
    private OrtEnvironment environment;
    private SentencePieceProcessor tokenizer;
    private Glue glue;
    private Layout layout;
    private double silencePower;
    /**
     * Set only after every session, the tokenizer and the glue tensors are in place. Replacing the
     * old "sessions is not empty" test with an explicit flag is what stops a half-finished init from
     * answering the next {@link #initialize()} successfully while a session is still missing.
     */
    private boolean initialized;

    PocketModelRuntime(IGameEnvironment env, Path modelDir, int decoderContextFrames, InferenceResourcePolicy resourcePolicy) {
        this.env = env;
        this.modelDir = modelDir;
        if (decoderContextFrames < 1) throw new IllegalArgumentException("Missing Pocket decoder context window");
        this.historyFrames = decoderContextFrames - 1;
        this.resourcePolicy = resourcePolicy == null ? InferenceResourcePolicy.systemDefault() : resourcePolicy;
    }

    synchronized void initialize() throws Exception {
        if (initialized) {
            return;
        }
        try {
            NativeLibraryLoader.ensureLoaded();
            environment = OrtEnvironment.getEnvironment();
            try (var reader = Files.newBufferedReader(modelDir.resolve("runtime.json"))) {
                layout = new Gson().fromJson(reader, Layout.class);
            }
            if (layout == null || layout.layers() < 1 || layout.heads() != HEADS || layout.headDim() != HEAD_DIM
                    || layout.latentDim() != LATENT_DIM || layout.sampleRate() != SAMPLE_RATE
                    || layout.hop() != MIMI_FRAME_SIZE || layout.decoderState() == null) {
                throw new IllegalStateException("Unsupported Pocket runtime layout");
            }
            int threads = resourcePolicy.pocketTtsThreads();
            for (String name : List.of("conditioner", "flowlm_prefill", "flowlm_step", "mimi_encode", "mimi_decode")) {
                // SessionOptions is only read while a session is built, so it is released here: keeping it
                // until close(), or losing it on the exception path, leaks one native config object per
                // graph on every load.
                try (OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
                    options.setIntraOpNumThreads(threads);
                    sessions.put(name, environment.createSession(
                            modelDir.resolve(name + ".onnx").toString(), options));
                }
            }
            validateGraphLayout();
            tokenizer = new SentencePieceProcessor(modelDir.resolve("tokenizer.model"));
            glue = Glue.load(modelDir.resolve("ort_glue.npz"));
            env.info("Pocket-TTS runtime initialized: threads=" + threads);
            silencePower = measureCodecSilence();
            initialized = true;
        } catch (Exception | Error failure) {
            // A partially built runtime must not survive: release what it did create so the next
            // initialize() really retries instead of reporting success with sessions missing.
            close();
            throw failure;
        }
    }

    private void validateGraphLayout() throws OrtException {
        for (String graph : List.of("flowlm_prefill", "flowlm_step")) {
            OrtSession session = require(graph);
            if (session.getInputNames().size() != 3L + 2L * layout.layers()) {
                throw new IllegalStateException("Unexpected Pocket layer count in " + graph);
            }
            boolean step = graph.equals("flowlm_step");
            Set<String> inputs = new HashSet<>(step ? List.of("latent", "noise", "offset") : List.of("cond", "mask", "offset"));
            Set<String> outputs = new HashSet<>(step ? List.of("latent_out", "eos_logit") : List.of("hidden"));
            for (int layer = 0; layer < layout.layers(); layer++) {
                for (String key : List.of("k", "v")) {
                    inputs.add(key + "_past_" + layer);
                    outputs.add(key + "_new_" + layer);
                }
            }
            if (!session.getInputNames().equals(inputs) || !session.getOutputNames().equals(outputs)) {
                throw new IllegalStateException("Unexpected Pocket cache names in " + graph);
            }
        }

        OrtSession decoder = require("mimi_decode");
        var inputs = decoder.getInputInfo();
        var outputs = decoder.getOutputInfo();
        if (inputs.size() != layout.decoderState().size() + 1 || !inputs.containsKey("latent") || !outputs.containsKey("audio")) {
            throw new IllegalStateException("Unexpected Pocket decoder state count");
        }
        for (var entry : layout.decoderState().entrySet()) {
            String name = entry.getKey();
            var input = inputs.get(name);
            var output = outputs.get(name + "_out");
            long[] shape = entry.getValue();
            if (name.equals("latent") || shape == null || input == null || output == null
                    || !(input.getInfo() instanceof TensorInfo in) || !(output.getInfo() instanceof TensorInfo out)) {
                throw new IllegalStateException("Missing Pocket decoder state: " + name);
            }
            long[] expected = in.getShape();
            OnnxJavaType type = expected.length == 0 ? OnnxJavaType.INT64 : OnnxJavaType.FLOAT;
            if (expected.length == 3 && expected[0] == -1) expected[0] = 0;
            if (!Arrays.equals(shape, expected) || in.type != type || out.type != type
                    || out.getShape().length != shape.length
                    || !(shape.length == 0 || (shape.length == 2 && shape[0] > 0 && shape[1] > 0)
                    || (shape.length == 3 && shape[0] == 0 && shape[1] > 0 && shape[2] > 0))) {
                throw new IllegalStateException("Unsupported Pocket decoder state: " + name);
            }
        }
    }

    int sampleRate() {
        return SAMPLE_RATE;
    }

    SentencePieceProcessor tokenizer() {
        return tokenizer;
    }

    Glue glue() {
        return glue;
    }

    float[][] conditioner(int[] tokens) throws Exception {
        long[] ids = new long[tokens.length];
        for (int i = 0; i < tokens.length; i++) {
            ids[i] = tokens[i];
        }
        try (OnnxTensor tensor = OnnxTensor.createTensor(environment, LongBuffer.wrap(ids), new long[]{1, tokens.length});
             OrtSession.Result result = require("conditioner").run(Map.of("tokens", tensor))) {
            return ((float[][][]) result.get("embeddings").orElseThrow().getValue())[0];
        }
    }

    float[][] encodeVoice(float[] pcm24k) throws Exception {
        try (OnnxTensor tensor = OnnxTensor.createTensor(environment, FloatBuffer.wrap(pcm24k), new long[]{1, 1, pcm24k.length});
             OrtSession.Result result = require("mimi_encode").run(Map.of("wav", tensor))) {
            return ((float[][][]) result.get("latents").orElseThrow().getValue())[0];
        }
    }

    float[][] projectVoice(float[][] latents) {
        float[] weight = glue.speakerProjection;
        float[][] out = new float[latents.length][DIM];
        for (int t = 0; t < latents.length; t++) {
            for (int o = 0; o < DIM; o++) {
                float sum = 0f;
                int base = o * LATENT_DIM;
                for (int c = 0; c < LATENT_DIM; c++) {
                    sum += weight[base + c] * latents[t][c];
                }
                out[t][o] = sum;
            }
        }
        return out;
    }

    float[][] prependBos(float[][] conditioning) {
        float[][] out = new float[conditioning.length + 1][DIM];
        System.arraycopy(glue.bosBeforeVoice, 0, out[0], 0, DIM);
        System.arraycopy(conditioning, 0, out, 1, conditioning.length);
        return out;
    }

    State newState(int capacity) {
        return new State(capacity, layout.layers());
    }

    void prefill(float[][] conditioning, State state) throws Exception {
        int t = conditioning.length;
        int off = state.offset;
        int tk = off + t;
        if (tk > state.capacity) {
            throw new IllegalStateException("Pocket FlowLM state capacity exceeded");
        }
        float[] condFlat = new float[t * DIM];
        for (int i = 0; i < t; i++) {
            System.arraycopy(conditioning[i], 0, condFlat, i * DIM, DIM);
        }
        float[] mask = new float[t * tk];
        for (int q = 0; q < t; q++) {
            for (int k = 0; k < tk; k++) {
                mask[q * tk + k] = k <= off + q ? 0f : -1e9f;
            }
        }

        try (TensorInputs inputs = new TensorInputs()) {
            inputs.feeds.put("cond", OnnxTensor.createTensor(environment, FloatBuffer.wrap(condFlat), new long[]{1, t, DIM}));
            inputs.feeds.put("mask", OnnxTensor.createTensor(environment, FloatBuffer.wrap(mask), new long[]{1, 1, t, tk}));
            inputs.feeds.put("offset", OnnxTensor.createTensor(environment, FloatBuffer.wrap(new float[]{off}), new long[]{1}));
            for (int layer = 0; layer < state.keys.length; layer++) {
                inputs.feeds.put("k_past_" + layer, stateTensor(state.keys[layer], off));
                inputs.feeds.put("v_past_" + layer, stateTensor(state.values[layer], off));
            }
            try (OrtSession.Result result = require("flowlm_prefill").run(inputs.feeds)) {
                for (int layer = 0; layer < state.keys.length; layer++) {
                    state.writeKeys(layer, off, (float[][][][]) result.get("k_new_" + layer).orElseThrow().getValue());
                    state.writeValues(layer, off, (float[][][][]) result.get("v_new_" + layer).orElseThrow().getValue());
                }
            }
        }
        state.offset = tk;
    }

    Step step(float[] latent, float[] noise, State state) throws Exception {
        int off = state.offset;
        try (TensorInputs inputs = new TensorInputs()) {
            inputs.feeds.put("latent", OnnxTensor.createTensor(environment, FloatBuffer.wrap(latent), new long[]{1, 1, LATENT_DIM}));
            inputs.feeds.put("noise", OnnxTensor.createTensor(environment, FloatBuffer.wrap(noise), new long[]{1, LATENT_DIM}));
            inputs.feeds.put("offset", OnnxTensor.createTensor(environment, FloatBuffer.wrap(new float[]{off}), new long[]{1}));
            for (int layer = 0; layer < state.keys.length; layer++) {
                inputs.feeds.put("k_past_" + layer, stateTensor(state.keys[layer], off));
                inputs.feeds.put("v_past_" + layer, stateTensor(state.values[layer], off));
            }
            try (OrtSession.Result result = require("flowlm_step").run(inputs.feeds)) {
                for (int layer = 0; layer < state.keys.length; layer++) {
                    state.writeKeys(layer, off, (float[][][][]) result.get("k_new_" + layer).orElseThrow().getValue());
                    state.writeValues(layer, off, (float[][][][]) result.get("v_new_" + layer).orElseThrow().getValue());
                }
                state.offset++;
                float[] next = ((float[][]) result.get("latent_out").orElseThrow().getValue())[0];
                float eos = ((float[][]) result.get("eos_logit").orElseThrow().getValue())[0][0];
                return new Step(next, eos > 0.0f);
            }
        }
    }

    float[] decode(List<float[]> latents, int batchSize, BooleanSupplier cancelled) throws Exception {
        if (batchSize < 1) {
            throw new IllegalArgumentException("Pocket decoder batch size must be positive");
        }
        StreamingDecoder decoder = openStreamingDecoder();
        float[] samples = new float[0];
        int sampleCount = 0;
        for (int start = 0; start < latents.size(); start += batchSize) {
            throwIfCancelled(cancelled);
            int end = Math.min(latents.size(), start + batchSize);
            float[] chunk = decoder.decode(latents.subList(start, end));
            throwIfCancelled(cancelled);
            int required = Math.addExact(sampleCount, chunk.length);
            if (required > samples.length) {
                long expanded = Math.max(required, Math.max(4096L, (long) samples.length * 2));
                if (expanded > Integer.MAX_VALUE) {
                    throw new IllegalStateException("Pocket decoder output exceeds the supported array size");
                }
                samples = Arrays.copyOf(samples, (int) expanded);
            }
            System.arraycopy(chunk, 0, samples, sampleCount, chunk.length);
            sampleCount = required;
        }
        throwIfCancelled(cancelled);
        return Arrays.copyOf(samples, sampleCount);
    }

    static void throwIfCancelled(BooleanSupplier cancelled) {
        if (cancelled != null && cancelled.getAsBoolean()) {
            throw new CancellationException("Pocket-TTS synthesis was cancelled");
        }
    }

    /** Measure the installed encoder/decoder pair once, using an independent decoder state. */
    private double measureCodecSilence() throws Exception {
        float[][] frames = encodeVoice(new float[4 * frameSize()]);
        var state = new MimiState();
        float[] decoded = null;
        for (float[] frame : frames) {
            decoded = state.decode(frame, 1);
        }
        if (decoded == null || decoded.length == 0) throw new IllegalStateException("Empty Mimi calibration");
        double energy = 0;
        for (float sample : decoded) energy += sample * (double) sample;
        return energy / decoded.length;
    }

    StreamingDecoder openStreamingDecoder() {
        return new StreamingDecoder();
    }

    /**
     * Stateful Mimi decoder. One instance per synthesis request; the decoder thread owns it for the
     * whole lifetime of that request.
     */
    final class StreamingDecoder {
        private final MimiState mimi = new MimiState();
        private final PocketSilenceExpander expander = new PocketSilenceExpander(silencePower, SAMPLE_RATE);
        private boolean first = true;

        float[] decode(List<float[]> latents) throws Exception {
            int t = latents.size();
            float[] latent = new float[t * LATENT_DIM];
            for (int i = 0; i < t; i++) {
                for (int c = 0; c < LATENT_DIM; c++) {
                    latent[i * LATENT_DIM + c] = latents.get(i)[c] * glue.latentStd[c] + glue.latentMean[c];
                }
            }
            float[] chunk = mimi.decode(latent, t);
            expander.process(chunk);
            if (first) {
                int fade = Math.min(120, chunk.length);
                for (int i = 0; i < fade; i++) {
                    chunk[i] *= i / (float) fade;
                }
                first = false;
            }
            return chunk;
        }
    }

    private OnnxTensor stateTensor(FloatBuffer state, int length) throws OrtException {
        return OnnxTensor.createTensor(
                environment,
                state.slice(0, length * HEADS * HEAD_DIM),
                new long[]{1, length, HEADS, HEAD_DIM});
    }

    private static final class TensorInputs implements AutoCloseable {
        private final Map<String, OnnxTensor> feeds = new HashMap<>();

        @Override
        public void close() {
            feeds.values().forEach(OnnxTensor::close);
        }
    }

    private OrtSession require(String name) {
        OrtSession session = sessions.get(name);
        if (session == null) {
            throw new IllegalStateException("Pocket session is unavailable: " + name);
        }
        return session;
    }

    @Override
    public synchronized void close() {
        for (OrtSession session : sessions.values()) {
            try {
                session.close();
            } catch (Exception e) {
                env.warn("Pocket-TTS session close failed: " + e.getMessage());
            }
        }
        sessions.clear();
        glue = null;
        tokenizer = null;
        // Closing has to reset the flag, otherwise a closed runtime would answer the next
        // initialize() without loading anything.
        initialized = false;
    }

    record Step(float[] latent, boolean eos) {
    }

    static final class State {
        final FloatBuffer[] keys;
        final FloatBuffer[] values;
        final int capacity;
        int offset;

        State(int capacity, int layers) {
            keys = new FloatBuffer[layers];
            values = new FloatBuffer[layers];
            this.capacity = capacity;
            int bytes = Math.multiplyExact(capacity, HEADS * HEAD_DIM * Float.BYTES);
            for (int layer = 0; layer < layers; layer++) {
                keys[layer] = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder()).asFloatBuffer();
                values[layer] = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder()).asFloatBuffer();
            }
        }

        void writeKeys(int layer, int off, float[][][][] out) {
            write(keys[layer], off, out);
        }

        void writeValues(int layer, int off, float[][][][] out) {
            write(values[layer], off, out);
        }

        private static void write(FloatBuffer target, int off, float[][][][] out) {
            int t = out[0].length;
            for (int i = 0; i < t; i++) {
                for (int head = 0; head < HEADS; head++) {
                    target.put(((off + i) * HEADS + head) * HEAD_DIM, out[0][i][head], 0, HEAD_DIM);
                }
            }
        }
    }

    private final class MimiState {
        // Carry only the finite receptive field. RoPE offsets remain absolute as the window slides.
        private final Map<String, float[]> buffers = new HashMap<>();
        private final Map<String, Long> offsets = new HashMap<>();

        MimiState() {
            layout.decoderState().forEach((name, shape) -> {
                if (shape.length == 0) {
                    offsets.put(name, 0L);
                } else {
                    int elements = 1;
                    for (long dimension : shape) elements = Math.multiplyExact(elements, Math.toIntExact(dimension));
                    buffers.put(name, new float[elements]);
                }
            });
        }

        float[] decode(float[] latent, int frames) throws Exception {
            try (TensorInputs inputs = new TensorInputs()) {
                inputs.feeds.put("latent", OnnxTensor.createTensor(environment,
                        FloatBuffer.wrap(latent), new long[]{frames, LATENT_DIM}));
                for (var entry : buffers.entrySet()) {
                    String name = entry.getKey();
                    float[] data = entry.getValue();
                    long[] shape = layout.decoderState().get(name).clone();
                    if (shape[0] == 0) shape[0] = data.length / (shape[1] * shape[2]);
                    inputs.feeds.put(name, OnnxTensor.createTensor(environment, FloatBuffer.wrap(data), shape));
                }
                for (var entry : offsets.entrySet()) {
                    inputs.feeds.put(entry.getKey(), OnnxTensor.createTensor(environment,
                            LongBuffer.wrap(new long[]{entry.getValue()}), new long[0]));
                }
                try (OrtSession.Result result = require("mimi_decode").run(inputs.feeds)) {
                    buffers.replaceAll((name, previous) -> {
                        FloatBuffer buffer = output(result, name + "_out").getFloatBuffer();
                        long[] shape = layout.decoderState().get(name);
                        if (shape[0] == 0) {
                            int keep = Math.toIntExact(historyFrames * shape[1] * shape[2]);
                            buffer.position(Math.max(0, buffer.limit() - keep));
                        }
                        float[] samples = previous.length == buffer.remaining() ? previous : new float[buffer.remaining()];
                        buffer.get(samples);
                        return samples;
                    });
                    offsets.replaceAll((name, previous) -> output(result, name + "_out").getLongBuffer().get());
                    FloatBuffer pcm = output(result, "audio").getFloatBuffer();
                    float[] samples = new float[pcm.remaining()];
                    pcm.get(samples);
                    return samples;
                }
            }
        }

        private static OnnxTensor output(OrtSession.Result result, String name) {
            return (OnnxTensor) result.get(name).orElseThrow();
        }
    }

    static final class Glue {
        final float[] bosBeforeVoice;
        final float[] latentMean;
        final float[] latentStd;
        final float[] speakerProjection;

        private Glue(float[] bosBeforeVoice, float[] latentMean, float[] latentStd, float[] speakerProjection) {
            this.bosBeforeVoice = bosBeforeVoice;
            this.latentMean = latentMean;
            this.latentStd = latentStd;
            this.speakerProjection = speakerProjection;
        }

        static Glue load(Path npz) throws Exception {
            try (ZipFile zip = new ZipFile(npz.toFile())) {
                return new Glue(
                        readNpy(zip, "bos_before_voice.npy", 1, 1, DIM),
                        readNpy(zip, "emb_mean.npy", LATENT_DIM),
                        readNpy(zip, "emb_std.npy", LATENT_DIM),
                        readNpy(zip, "speaker_proj.npy", DIM, LATENT_DIM));
            }
        }

        private static float[] readNpy(ZipFile zip, String name, int... shape) throws IOException {
            ZipEntry entry = zip.getEntry(name);
            if (entry == null) throw new IOException("Missing Pocket glue tensor: " + name);
            int elements = Arrays.stream(shape).reduce(1, Math::multiplyExact);
            int dataBytes = elements * Float.BYTES;
            try (var input = zip.getInputStream(entry)) {
                byte[] prefix = input.readNBytes(10);
                if (prefix.length != 10 || prefix[0] != (byte) 0x93
                        || !"NUMPY".equals(new String(prefix, 1, 5, StandardCharsets.US_ASCII))
                        || prefix[6] != 1 || prefix[7] != 0) {
                    throw new IOException("Unsupported NPY format: " + name);
                }
                int headerLength = Short.toUnsignedInt(ByteBuffer.wrap(prefix).order(ByteOrder.LITTLE_ENDIAN).getShort(8));
                String header = new String(input.readNBytes(headerLength), StandardCharsets.US_ASCII).replaceAll("\\s+", "");
                String dimensions = Arrays.toString(shape).replaceAll("[\\[\\] ]", "") + (shape.length == 1 ? "," : "");
                if (entry.getSize() != 10L + headerLength + dataBytes || !header.contains("'descr':'<f4'")
                        || !header.contains("'fortran_order':False") || !header.contains("'shape':(" + dimensions + ")")) {
                    throw new IOException("Invalid Pocket glue tensor layout: " + name);
                }
                byte[] data = input.readNBytes(dataBytes);
                if (data.length != dataBytes || input.read() != -1) throw new IOException("Invalid Pocket glue tensor size: " + name);
                float[] values = new float[elements];
                ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(values);
                return values;
            }
        }
    }

    static int frameSize() {
        return MIMI_FRAME_SIZE;
    }
}
