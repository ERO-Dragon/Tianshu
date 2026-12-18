package com.rheinmetal.tianshu.echo.synthesis.zonos3;

import java.util.Arrays;
import java.util.function.DoubleSupplier;

/**
 * Turns one step of logits into the next frame's codes.
 *
 * <p>The order of the operations is the release's and matters: masking the special tokens first, then the repetition
 * penalty over the recent history, then temperature, top-k, the softmax, top-p and min-p, and only then one draw per
 * codebook. Each of those filters changes which tokens are reachable, so applying them in a different order samples a
 * different distribution even though every step looks reasonable on its own.</p>
 *
 * <p>The draw is an inverse-CDF pick from the surviving probabilities, and it takes its uniform values from outside so a
 * caller (or a test) can fix them. Nothing here depends on the language model.</p>
 */
public final class Zonos3Sampler {
    /** The sampling request, already clamped the way the release clamps it. */
    public record Settings(
            double temperature,
            int topK,
            double topP,
            double minP,
            int repetitionWindow,
            double repetitionPenalty,
            int repetitionCodebooks
    ) {
        public Settings {
            if (!(temperature > 0.0) || !Double.isFinite(temperature)) {
                throw new IllegalArgumentException("temperature must be a finite positive number: " + temperature);
            }
            if (!(topP >= 0.0 && topP <= 1.0)) {
                throw new IllegalArgumentException("topP must be in [0, 1]: " + topP);
            }
            if (!(minP >= 0.0)) {
                throw new IllegalArgumentException("minP must be nonnegative: " + minP);
            }
            if (repetitionWindow < 0 || repetitionCodebooks < 0) {
                throw new IllegalArgumentException("repetition window and codebook count must be nonnegative");
            }
            if (!(repetitionPenalty >= 1.0)) {
                throw new IllegalArgumentException("repetitionPenalty must be at least 1: " + repetitionPenalty);
            }
        }
    }

    /**
     * The probabilities one row is drawn from, restricted to the drawable width.
     *
     * <p>Exposed separately from {@link #draw} so the filter chain can be checked against the reference on its own,
     * where a wrong mask or a missed renormalisation is visible before it turns into an audible artefact.</p>
     *
     * @param logits one row per codebook, {@code [codebooks][vocabulary]} raw logits
     * @param history the frame history the repetition penalty reads, one row per frame, first {@code codebooks}
     *                columns used
     */
    public float[][] probabilities(
            float[][] logits,
            Settings settings,
            int[][] history,
            int generated,
            int codebookSize,
            int pad,
            int stop
    ) {
        int codebooks = logits.length;
        int vocabulary = logits[0].length;
        float[][] masked = new float[codebooks][vocabulary];
        for (int book = 0; book < codebooks; book++) {
            if (logits[book].length != vocabulary) {
                throw new IllegalArgumentException(
                        "codebook " + book + " has " + logits[book].length + " logits, expected " + vocabulary);
            }
            for (int token = 0; token < vocabulary; token++) {
                // The pad is never produced and neither is anything above the codebook range except the stop token.
                boolean invalid = token == pad || (token >= codebookSize && token != stop);
                masked[book][token] = invalid ? Float.NEGATIVE_INFINITY : logits[book][token];
            }
        }

        if (settings.repetitionWindow() > 0 && settings.repetitionPenalty() > 1.0 && settings.repetitionCodebooks() > 0) {
            int active = Math.min(settings.repetitionWindow(), generated);
            if (active > 0 && history.length > 0) {
                applyRepetitionPenalty(masked, settings, history, active, codebookSize);
            }
        }

        float temperature = (float) Math.max(settings.temperature(), 1.0e-8);
        for (int book = 0; book < codebooks; book++) {
            for (int token = 0; token < vocabulary; token++) {
                masked[book][token] /= temperature;
            }
        }

        if (settings.topK() > 0 && settings.topK() < vocabulary) {
            applyTopK(masked, settings.topK());
        }

        float[][] probabilities = softmax(masked);

        if (settings.topP() > 0.0 && settings.topP() < 1.0) {
            applyTopP(probabilities, (float) settings.topP());
        }
        if (settings.minP() > 0.0) {
            applyMinP(probabilities, (float) settings.minP());
        }
        applyEmptyRowFallback(probabilities, masked);

        int width = Math.max(stop, pad) + 1;
        float[][] drawable = new float[codebooks][];
        for (int book = 0; book < codebooks; book++) {
            drawable[book] = Arrays.copyOf(probabilities[book], Math.min(width, vocabulary));
        }
        return drawable;
    }

    /**
     * One draw per codebook from {@code probabilities}, appending the text vocabulary marker the next row carries.
     *
     * @param uniforms one uniform in {@code [0, 1)} per codebook, drawn in order
     * @return a row of {@code codebooks + 1} ids, the last one {@code textVocab}
     */
    public int[] draw(float[][] probabilities, int textVocab, DoubleSupplier uniforms) {
        int[] row = new int[probabilities.length + 1];
        for (int book = 0; book < probabilities.length; book++) {
            row[book] = pick(probabilities[book], uniforms.getAsDouble());
        }
        row[probabilities.length] = textVocab;
        return row;
    }

    /** The filters, the draw and the marker in one call: the reference's {@code sample_tts} for a single row. */
    public int[] nextRow(
            float[][] logits,
            Settings settings,
            int[][] history,
            int generated,
            int codebookSize,
            int pad,
            int stop,
            int textVocab,
            DoubleSupplier uniforms
    ) {
        return draw(probabilities(logits, settings, history, generated, codebookSize, pad, stop), textVocab, uniforms);
    }

    /**
     * The smallest index whose cumulative probability exceeds {@code uniform} of the row's mass.
     *
     * <p>That is the inverse of the cumulative distribution, so it draws from exactly the stored table; an index is
     * only reachable when it kept a non-zero probability.</p>
     */
    private static int pick(float[] probabilities, double uniform) {
        double fraction = Math.min(Math.max(uniform, 0.0), 1.0 - Math.pow(2.0, -24.0));
        double threshold = fraction * sum(probabilities);
        double cumulative = 0.0;
        for (int index = 0; index < probabilities.length; index++) {
            cumulative += probabilities[index];
            if (cumulative > threshold) {
                return index;
            }
        }
        return probabilities.length - 1;
    }

    private static void applyRepetitionPenalty(
            float[][] logits, Settings settings, int[][] history, int active, int codebookSize
    ) {
        int codebooks = Math.min(settings.repetitionCodebooks(), logits.length);
        int start = Math.max(0, history.length - active);
        float penalty = (float) Math.max(settings.repetitionPenalty(), 1.0);
        for (int book = 0; book < codebooks; book++) {
            boolean[] seen = new boolean[logits[book].length];
            for (int row = start; row < history.length; row++) {
                int[] frame = history[row];
                if (frame == null || book >= frame.length) {
                    continue;
                }
                int token = frame[book];
                if (token >= 0 && token < codebookSize && token < seen.length) {
                    seen[token] = true;
                }
            }
            for (int token = 0; token < seen.length; token++) {
                if (!seen[token]) {
                    continue;
                }
                float value = logits[book][token];
                logits[book][token] = value > 0.0f ? value / penalty : value * penalty;
            }
        }
    }

    private static void applyTopK(float[][] logits, int topK) {
        for (float[] row : logits) {
            float[] sorted = Arrays.copyOf(row, row.length);
            Arrays.sort(sorted);
            // Keep everything at or above the k-th largest value; ties stay in, as in the reference.
            float threshold = sorted[sorted.length - topK];
            for (int token = 0; token < row.length; token++) {
                if (row[token] < threshold) {
                    row[token] = Float.NEGATIVE_INFINITY;
                }
            }
        }
    }

    private static float[][] softmax(float[][] logits) {
        float[][] probabilities = new float[logits.length][];
        for (int book = 0; book < logits.length; book++) {
            float[] row = logits[book];
            float maximum = Float.NEGATIVE_INFINITY;
            for (float value : row) {
                maximum = Math.max(maximum, value);
            }
            double total = 0.0;
            float[] out = new float[row.length];
            for (int token = 0; token < row.length; token++) {
                double value = Math.exp(row[token] - maximum);
                out[token] = (float) value;
                total += out[token];
            }
            if (total > 0.0) {
                for (int token = 0; token < out.length; token++) {
                    out[token] = (float) (out[token] / total);
                }
            }
            probabilities[book] = out;
        }
        return probabilities;
    }

    private static void applyTopP(float[][] probabilities, float topP) {
        for (float[] row : probabilities) {
            int[] order = descendingOrder(row);
            float cumulative = 0.0f;
            boolean[] keep = new boolean[row.length];
            // The heap yields ascending order, so the descending pass reads it backwards.
            for (int position = order.length - 1; position >= 0; position--) {
                int index = order[position];
                // Everything past the point where the mass already exceeds topP is dropped.
                keep[index] = cumulative <= topP;
                cumulative += row[index];
            }
            renormalise(row, keep);
        }
    }

    /** The row's indices, most probable first, without boxing or allocating per element. */
    private static int[] descendingOrder(float[] values) {
        int[] order = new int[values.length];
        for (int index = 0; index < order.length; index++) {
            order[index] = index;
        }
        heapsortAscending(order, values);
        return order;
    }

    /** A max-heap sort, so {@code order} comes out sorted by ascending value. */
    private static void heapsortAscending(int[] order, float[] values) {
        int size = order.length;
        for (int start = size / 2 - 1; start >= 0; start--) {
            siftDown(order, values, start, size);
        }
        for (int end = size - 1; end > 0; end--) {
            int swap = order[0];
            order[0] = order[end];
            order[end] = swap;
            siftDown(order, values, 0, end);
        }
    }

    private static void siftDown(int[] order, float[] values, int root, int size) {
        while (true) {
            int left = 2 * root + 1;
            if (left >= size) {
                return;
            }
            int largest = left;
            int right = left + 1;
            if (right < size && values[order[right]] > values[order[left]]) {
                largest = right;
            }
            // A max-heap: the parent only sinks while a child is larger.
            if (values[order[largest]] <= values[order[root]]) {
                return;
            }
            int swap = order[root];
            order[root] = order[largest];
            order[largest] = swap;
            root = largest;
        }
    }

    private static void applyMinP(float[][] probabilities, float minP) {
        for (float[] row : probabilities) {
            float maximum = 0.0f;
            for (float value : row) {
                maximum = Math.max(maximum, value);
            }
            float threshold = minP * maximum;
            boolean[] keep = new boolean[row.length];
            for (int index = 0; index < row.length; index++) {
                keep[index] = row[index] >= threshold;
            }
            renormalise(row, keep);
        }
    }

    private static void renormalise(float[] row, boolean[] keep) {
        double total = 0.0;
        for (int index = 0; index < row.length; index++) {
            if (!keep[index]) {
                row[index] = 0.0f;
            }
            total += row[index];
        }
        if (total > 0.0) {
            for (int index = 0; index < row.length; index++) {
                row[index] = (float) (row[index] / total);
            }
        }
    }

    /** A row whose filters removed all mass falls back to the most likely token of the masked logits. */
    private static void applyEmptyRowFallback(float[][] probabilities, float[][] logits) {
        for (int book = 0; book < probabilities.length; book++) {
            float[] row = probabilities[book];
            if (sum(row) > 0.0) {
                continue;
            }
            int best = 0;
            for (int token = 1; token < logits[book].length; token++) {
                if (logits[book][token] > logits[book][best]) {
                    best = token;
                }
            }
            Arrays.fill(row, 0.0f);
            row[best] = 1.0f;
        }
    }

    private static double sum(float[] values) {
        double total = 0.0;
        for (float value : values) {
            total += value;
        }
        return total;
    }
}
