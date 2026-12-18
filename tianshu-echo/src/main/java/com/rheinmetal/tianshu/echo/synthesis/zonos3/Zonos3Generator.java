package com.rheinmetal.tianshu.echo.synthesis.zonos3;

import ai.onnxruntime.OrtException;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleSupplier;

/**
 * The autoregressive loop: prompt, sample a frame, feed it back, stop when every codebook has finished.
 *
 * <p>Three details of the release's loop are reproduced because the audio depends on them. A cold start keeps the
 * delay triangle padding for the first few frames. The end of speech is the frame where the <em>earliest</em> codebook
 * put its stop token, after which the loop keeps going for {@code codebooks + 1} more frames so the slower codebooks
 * can finish too. And with speaker guidance on, both branches run and their logits are mixed before sampling.</p>
 */
public final class Zonos3Generator {
    /** The hidden-state delta applied when a frame is sampled, or {@code null} for none: the voice-control hook. */
    @FunctionalInterface
    public interface HiddenSteering {
        float[] at(int frame);
    }

    /**
     * @param rows        every row the loop produced, the prompt excluded
     * @param endOfAudio  the aligned frame the loop stopped after, or {@code -1} when the budget ran out first
     */
    public record Result(int[][] rows, int endOfAudio) {
        public Result {
            rows = rows.clone();
        }
    }

    private final Zonos3LanguageModel model;
    private final Zonos3Sampler sampler;
    private final Zonos3Config config;

    public Zonos3Generator(Zonos3LanguageModel model, Zonos3Sampler sampler, Zonos3Config config) {
        this.model = model;
        this.sampler = sampler;
        this.config = config;
    }

    /**
     * @param prompt      the built prompt; its condition branch supplies the rows
     * @param cfgScale    speaker guidance scale, {@code 1} to run the condition branch alone
     * @param maxNewFrames how many frames the loop may produce before it gives up
     * @param cancelled   polled once per frame; a cancelled request throws instead of returning a half utterance
     */
    public Result generate(
            Zonos3Prompt prompt,
            double cfgScale,
            Zonos3Sampler.Settings sampling,
            long seed,
            int maxNewFrames,
            BooleanSupplier cancelled,
            HiddenSteering steering
    ) throws OrtException {
        if (prompt == null) {
            throw new IllegalArgumentException("a prompt is required");
        }
        if (maxNewFrames <= 0) {
            throw new IllegalArgumentException("maxNewFrames must be positive: " + maxNewFrames);
        }
        if (!(cfgScale >= 0.0) || !Double.isFinite(cfgScale)) {
            throw new IllegalArgumentException("cfgScale must be a finite nonnegative number: " + cfgScale);
        }
        boolean guided = prompt.hasTwin() && cfgScale != 1.0;
        if (cfgScale != 1.0 && !prompt.hasTwin()) {
            throw new IllegalArgumentException("speaker guidance needs the classifier-free twin branch");
        }

        Zonos3Config.LanguageModel lm = config.lm();
        int codebooks = lm.codebooks();
        int pad = lm.audioPadId();
        int endOfAudio = lm.eoaId();

        SplittableRandom random = new SplittableRandom(seed);
        DoubleSupplier uniforms = random::nextDouble;

        int promptHeight = prompt.cond().height();
        int budget = Math.min(maxNewFrames, lm.maxSequenceLength() - Math.max(promptHeight,
                prompt.hasTwin() ? prompt.twin().height() : 0));
        if (budget <= 0) {
            throw new IllegalArgumentException(
                    "the prompt leaves no room to generate: " + promptHeight + " rows of " + lm.maxSequenceLength());
        }

        try (Zonos3LanguageModel.State condState = model.newState();
             Zonos3LanguageModel.State twinState = guided ? model.newState() : null) {
            float[][] logits = step(condState, prompt.cond(), prompt.cond().rows(), 0, null);
            float[][] twinLogits = guided
                    ? step(twinState, prompt.twin(), prompt.twin().rows(), 0, null) : null;
            int condRow = prompt.cond().height();
            int twinRow = prompt.hasTwin() ? prompt.twin().height() : 0;

            boolean coldStart = hasNoAudioPrefix(prompt.cond().rows(), codebooks, pad);
            List<int[]> rows = new ArrayList<>(budget);
            int[][] history = historyOf(prompt.cond().rows(), codebooks);
            int endFrame = -1;
            int countdown = -1;
            int remaining = budget;
            while (true) {
                float[][] mixed = mix(logits, twinLogits, cfgScale, guided);
                int generated = rows.size();
                int[] row = sampler.nextRow(mixed, sampling, history, generated,
                        lm.codebookSize(), pad, endOfAudio, lm.textVocab(), uniforms);
                if (coldStart && generated < codebooks - 1) {
                    // The delay triangle of a prompt with no audio prefix would otherwise start mid-frame.
                    for (int book = generated + 1; book < codebooks; book++) {
                        row[book] = pad;
                    }
                }
                rows.add(row);
                history = append(history, row, codebooks);
                remaining--;
                boolean finished = remaining <= 0;

                if (endFrame < 0) {
                    int lastStop = lastStopColumn(row, codebooks, endOfAudio);
                    if (lastStop >= 0) {
                        endFrame = Math.max(0, generated - lastStop);
                        // The codebooks stop within a few frames of each other, so the loop runs a few frames past
                        // the earliest stop token rather than cutting the utterance off mid-word.
                        countdown = codebooks + 1;
                    }
                }
                if (countdown > 0) {
                    countdown--;
                    finished = finished || countdown == 0;
                }
                if (finished) {
                    return new Result(rows.toArray(new int[0][]), endFrame);
                }
                if (cancelled != null && cancelled.getAsBoolean()) {
                    throw new Zonos3GenerationCancelledException(rows.size());
                }
                float[] hiddenDelta = delta(steering, rows.size());
                logits = step(condState, prompt.cond(), new int[][]{row}, condRow++, hiddenDelta);
                if (guided) {
                    twinLogits = step(twinState, prompt.twin(), new int[][]{row}, twinRow++, hiddenDelta);
                }
            }
        }
    }

    private float[][] step(
            Zonos3LanguageModel.State state,
            Zonos3Prompt.Branch branch,
            int[][] rows,
            int baseRow,
            float[] hiddenDelta
    ) throws OrtException {
        return model.step(state,
                Zonos3LanguageModel.Batch.of(config, branch, baseRow, rows, model.speakerDimension()),
                hiddenDelta);
    }

    private static float[][] mix(float[][] cond, float[][] twin, double scale, boolean guided) {
        if (!guided) {
            return cond;
        }
        float[][] mixed = new float[cond.length][];
        for (int book = 0; book < cond.length; book++) {
            mixed[book] = new float[cond[book].length];
            for (int token = 0; token < cond[book].length; token++) {
                // The release's guidance direction: the unconditional logits plus the scale times the difference.
                mixed[book][token] = (float) (twin[book][token] + scale * (cond[book][token] - twin[book][token]));
            }
        }
        return mixed;
    }

    private static float[] delta(HiddenSteering steering, int frame) {
        if (steering == null) {
            return null;
        }
        float[] delta = steering.at(frame);
        if (delta == null) {
            return null;
        }
        return delta;
    }

    private static boolean hasNoAudioPrefix(int[][] rows, int codebooks, int pad) {
        int[] last = rows[rows.length - 1];
        for (int book = 0; book < codebooks; book++) {
            if (last[book] != pad) {
                return false;
            }
        }
        return true;
    }

    private static int[][] historyOf(int[][] rows, int codebooks) {
        int[][] history = new int[rows.length][codebooks];
        for (int row = 0; row < rows.length; row++) {
            System.arraycopy(rows[row], 0, history[row], 0, codebooks);
        }
        return history;
    }

    private static int[][] append(int[][] history, int[] row, int codebooks) {
        int[][] grown = java.util.Arrays.copyOf(history, history.length + 1);
        int[] line = new int[codebooks];
        System.arraycopy(row, 0, line, 0, codebooks);
        grown[history.length] = line;
        return grown;
    }

    private static int lastStopColumn(int[] row, int codebooks, int endOfAudio) {
        int last = -1;
        for (int book = 0; book < codebooks; book++) {
            if (row[book] == endOfAudio) {
                last = book;
            }
        }
        return last;
    }
}
