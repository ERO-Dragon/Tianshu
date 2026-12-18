package com.rheinmetal.tianshu.echo.synthesis.zonos3;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import ai.onnxruntime.TensorInfo;

import java.nio.FloatBuffer;
import java.nio.LongBuffer;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One branch of the autoregressive language model, step by step.
 *
 * <p>The exported graph takes a whole run of rows plus its own recurrent state and returns the next logits together
 * with the state to feed next time. That state is the graph's, not ours: the KV cache, the convolution cache and the
 * gated-delay-network state are opaque tensors whose shapes the graph declares, so this class reads them from the
 * session instead of assuming them.</p>
 *
 * <p>A {@link State} is one conversation with the model. Speaker guidance runs two of them side by side over different
 * prompts, which is why the state is a separate object rather than a field here.</p>
 */
public final class Zonos3LanguageModel {
    private static final String IDS = "ids";
    private static final String SPEAKER_VECTOR = "speaker_vec";
    private static final String SPEAKER_FLAG = "speaker_flag";
    private static final String CONDITION_INDEX = "cond_index";
    private static final String HIDDEN_DELTA = "hidden_delta";
    private static final String LOGITS_TO_KEEP = "logits_to_keep";
    private static final String LOGITS = "logits";
    /** The recurrent state, in the order the graph returns it. */
    private static final List<String> STATE_INPUTS = List.of("past_k", "past_v", "conv_state", "gdn_state");

    private final OrtSession session;
    private final ai.onnxruntime.OrtEnvironment environment;
    private final int codebooks;
    private final int speakerDimension;
    private final int hiddenDimension;
    private final Map<String, long[]> stateShapes = new LinkedHashMap<>();
    private final int vocabulary;

    public Zonos3LanguageModel(Zonos3ModelRuntime runtime, Zonos3Config config) throws OrtException {
        this.session = runtime.session(Zonos3ModelRuntime.Graph.LM);
        this.environment = runtime.environment();
        this.codebooks = config.lm().codebooks();
        Map<String, ai.onnxruntime.NodeInfo> inputs = new LinkedHashMap<>();
        session.getInputInfo().forEach((name, info) -> inputs.put(name, info));
        for (String name : STATE_INPUTS) {
            ai.onnxruntime.NodeInfo info = inputs.get(name);
            if (info == null) {
                throw new IllegalStateException("the LM graph has no '" + name + "' input");
            }
            stateShapes.put(name, initialShape(info));
        }
        this.speakerDimension = lastDimension(inputs.get(SPEAKER_VECTOR), SPEAKER_VECTOR);
        this.hiddenDimension = lastDimension(inputs.get(HIDDEN_DELTA), HIDDEN_DELTA);
        this.vocabulary = lastDimension(session.getOutputInfo().get(LOGITS), LOGITS);
        if (session.getOutputInfo().size() != STATE_INPUTS.size() + 1) {
            // The state outputs are read positionally after the logits, so a graph that adds an output must fail here
            // rather than silently feeding logits back as a cache.
            throw new IllegalStateException("the LM graph returned " + session.getOutputInfo().size()
                    + " outputs; expected logits followed by " + STATE_INPUTS.size() + " state tensors");
        }
        if (speakerDimension != config.lm().speakerDimension()) {
            throw new IllegalStateException("the graph takes " + speakerDimension + "-value speaker rows, config says "
                    + config.lm().speakerDimension());
        }
    }

    public int codebooks() {
        return codebooks;
    }

    public int vocabulary() {
        return vocabulary;
    }

    public int speakerDimension() {
        return speakerDimension;
    }

    public State newState() {
        return new State();
    }

    /**
     * One step's rows plus the per-row conditioning the graph wants: the speaker vector on the row that carries it,
     * and the condition table indices on the rows the buckets sit on.
     *
     * <p>The rows are positioned absolutely: a decode step starts at row {@code promptHeight}, so nothing looks
     * conditioned even though the same branch produced it. Building this separately keeps that bookkeeping in one
     * place, and lets a test drive the graph with the exact same batch the loop would.</p>
     *
     * @param baseRow the absolute index of {@code rows[0]} inside the branch
     */
    public record Batch(int[][] ids, float[][] speakerVectors, int[] speakerFlags, int[] conditionIndex) {
        public Batch {
            int height = ids.length;
            if (height == 0) {
                throw new IllegalArgumentException("a step needs at least one row");
            }
            if (speakerVectors.length != height || speakerFlags.length != height || conditionIndex.length != height) {
                throw new IllegalArgumentException(
                        "every row needs a speaker vector entry, a flag and a condition index");
            }
        }

        public static Batch of(
                Zonos3Config config,
                Zonos3Prompt.Branch branch,
                int baseRow,
                int[][] rows,
                int speakerDimension
        ) {
            int height = rows.length;
            float[][] speakerVectors = new float[height][speakerDimension];
            int[] speakerFlags = new int[height];
            int[] conditionIndex = new int[height];
            java.util.Arrays.fill(conditionIndex, -1);
            if (branch.hasSpeaker() && baseRow == 0) {
                // The speaker vector sits on the branch's first row, which is row zero of the prompt and never of a
                // decode step: the graph would otherwise be told the speaker again on every frame.
                speakerVectors[0] = branch.speakerVector();
                speakerFlags[0] = 1;
            }
            if (branch.hasConditions()) {
                for (int index = 0; index < branch.conditionIds().length; index++) {
                    int row = branch.conditionStart() + index - baseRow;
                    if (row >= 0 && row < height) {
                        conditionIndex[row] = config.lm().conditionIndex(index, branch.conditionIds()[index]);
                    }
                }
            }
            return new Batch(rows, speakerVectors, speakerFlags, conditionIndex);
        }
    }

    /**
     * Feeds {@code rows} and returns the logits of the last one.
     *
     * @param batch       the rows and their conditioning
     * @param hiddenDelta the steering vector applied to this step, or {@code null} for none
     */
    public float[][] step(
            State state,
            Batch batch,
            float[] hiddenDelta
    ) throws OrtException {
        if (state == null) {
            throw new IllegalArgumentException("a language-model state is required");
        }
        if (state.closed) {
            throw new IllegalStateException("this language-model state is closed");
        }
        int[][] rows = batch.ids();
        int height = rows.length;
        if (height == 0) {
            throw new IllegalArgumentException("a step needs at least one row");
        }

        long[] ids = new long[height * (codebooks + 1)];
        for (int row = 0; row < height; row++) {
            int[] line = rows[row];
            if (line.length != codebooks + 1) {
                throw new IllegalArgumentException(
                        "row " + row + " holds " + line.length + " ids, expected " + (codebooks + 1));
            }
            for (int column = 0; column <= codebooks; column++) {
                ids[row * (codebooks + 1) + column] = line[column];
            }
        }
        float[] speaker = new float[height * speakerDimension];
        for (int row = 0; row < height; row++) {
            float[] vector = batch.speakerVectors()[row];
            if (vector == null || vector.length != speakerDimension) {
                throw new IllegalArgumentException(
                        "row " + row + " needs a " + speakerDimension + "-value speaker vector");
            }
            System.arraycopy(vector, 0, speaker, row * speakerDimension, speakerDimension);
        }
        long[] flags = new long[height];
        long[] conditions = new long[height];
        for (int row = 0; row < height; row++) {
            flags[row] = batch.speakerFlags()[row];
            conditions[row] = batch.conditionIndex()[row];
        }

        Map<String, OnnxTensor> feed = new LinkedHashMap<>();
        boolean previousHeld = state.previous != null;
        try {
            feed.put(IDS, OnnxTensor.createTensor(environment, LongBuffer.wrap(ids),
                    new long[]{height, codebooks + 1}));
            feed.put(SPEAKER_VECTOR, OnnxTensor.createTensor(environment, FloatBuffer.wrap(speaker),
                    new long[]{height, speakerDimension}));
            feed.put(SPEAKER_FLAG, OnnxTensor.createTensor(environment, LongBuffer.wrap(flags), new long[]{height}));
            feed.put(CONDITION_INDEX, OnnxTensor.createTensor(environment, LongBuffer.wrap(conditions),
                    new long[]{height}));
            feed.put(HIDDEN_DELTA, hiddenDelta == null
                    ? OnnxTensor.createTensor(environment, FloatBuffer.allocate(hiddenDimension),
                    new long[]{hiddenDimension})
                    : OnnxTensor.createTensor(environment, FloatBuffer.wrap(requireHidden(hiddenDelta, hiddenDimension)),
                    new long[]{hiddenDimension}));
            feed.put(LOGITS_TO_KEEP, OnnxTensor.createTensor(environment, LongBuffer.wrap(new long[]{1}),
                    new long[]{1}));
            for (int index = 0; index < STATE_INPUTS.size(); index++) {
                String name = STATE_INPUTS.get(index);
                // Output 0 is the logits; the state follows in the same order as the inputs.
                feed.put(name, previousHeld ? stateTensor(state, index + 1) : zeroState(name));
            }

            OrtSession.Result next = session.run(feed);
            float[][] logits;
            try {
                logits = readLogits(next.get(LOGITS).orElseThrow(
                        () -> new IllegalStateException("the LM graph returned no logits")));
            } catch (RuntimeException failure) {
                next.close();
                throw failure;
            }
            if (previousHeld) {
                state.previous.close();
            }
            state.previous = next;
            return logits;
        } finally {
            for (Map.Entry<String, OnnxTensor> entry : feed.entrySet()) {
                // The graph returns fresh state tensors, so the ones built here are ours to release; the ones taken
                // from the previous result belong to that result and are closed with it.
                if (previousHeld && STATE_INPUTS.contains(entry.getKey())) {
                    continue;
                }
                entry.getValue().close();
            }
        }
    }

    private static OnnxTensor stateTensor(State state, int outputIndex) {
        if (!(state.previous.get(outputIndex) instanceof OnnxTensor tensor)) {
            throw new IllegalStateException("LM output " + outputIndex + " is not a tensor");
        }
        return tensor;
    }

    private OnnxTensor zeroState(String name) throws OrtException {        long[] shape = stateShapes.get(name);
        long elements = 1;
        for (long dimension : shape) {
            elements *= dimension;
        }
        return OnnxTensor.createTensor(environment, FloatBuffer.allocate((int) elements), shape);
    }

    private float[][] readLogits(Object value) {
        if (!(value instanceof OnnxTensor tensor)) {
            throw new IllegalStateException("the LM produced " + value + " instead of logits");
        }
        long[] shape = tensor.getInfo().getShape();
        if (shape.length != 3 || shape[1] != codebooks) {
            throw new IllegalStateException("unexpected logits shape " + java.util.Arrays.toString(shape));
        }
        if (shape[0] != 1) {
            // Only the last row is ever used, so this is about the exported graph, not about the caller.
            throw new IllegalStateException("the LM kept " + shape[0] + " rows; ask for the last one only");
        }
        int width = (int) shape[2];
        FloatBuffer buffer = tensor.getFloatBuffer();
        float[][] logits = new float[codebooks][width];
        for (int book = 0; book < codebooks; book++) {
            buffer.get(logits[book], 0, width);
        }
        return logits;
    }

    private static float[] requireHidden(float[] values, int length) {
        if (values.length != length) {
            throw new IllegalArgumentException(
                    "the steering vector has " + values.length + " values, the graph takes " + length);
        }
        return values;
    }

    private static long[] initialShape(ai.onnxruntime.NodeInfo info) {
        if (!(info.getInfo() instanceof TensorInfo tensor)) {
            throw new IllegalStateException("graph input " + info + " is not a tensor");
        }
        long[] shape = tensor.getShape();
        long[] initial = new long[shape.length];
        for (int index = 0; index < shape.length; index++) {
            // A symbolic axis is the cache length, which starts empty.
            initial[index] = shape[index] < 0 ? 0 : shape[index];
        }
        return initial;
    }

    private static int lastDimension(ai.onnxruntime.NodeInfo info, String name) {
        if (info == null || !(info.getInfo() instanceof TensorInfo tensor)) {
            throw new IllegalStateException("the LM graph has no tensor input '" + name + "'");
        }
        long[] shape = tensor.getShape();
        if (shape.length == 0 || shape[shape.length - 1] <= 0) {
            throw new IllegalStateException("input '" + name + "' has no concrete last dimension");
        }
        return (int) shape[shape.length - 1];
    }

    /** One conversation with the model: the recurrent state the graph handed back last time. */
    public final class State implements AutoCloseable {
        private OrtSession.Result previous;
        private boolean closed;

        private State() {
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            if (previous != null) {
                previous.close();
                previous = null;
            }
        }
    }
}
