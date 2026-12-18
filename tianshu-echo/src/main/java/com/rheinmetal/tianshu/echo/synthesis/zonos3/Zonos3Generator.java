package com.rheinmetal.tianshu.echo.synthesis.zonos3;

import ai.onnxruntime.OrtException;

import java.util.SplittableRandom;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleSupplier;

/**
 * The autoregressive loop: prompt, sample a frame, feed it back, stop when every codebook has finished.
 *
 * <p>Three details of the release's loop are reproduced because the audio depends on them. A cold start keeps the
 * delay triangle padding for the first few frames. After the first stop token, the loop runs for another
 * {@code codebooks} rows so the slower codebooks can finish too. With speaker guidance on, both branches
 * run and their logits are mixed before sampling.</p>
 */
final class Zonos3Generator {
    /** The hidden-state delta applied when a frame is sampled, or {@code null} for none: the voice-control hook. */
    @FunctionalInterface
    interface HiddenSteering {
        float[] at(int frame);
    }

    private final Zonos3LanguageModel model;
    private final Zonos3Sampler sampler;
    private final Zonos3Config config;

    Zonos3Generator(Zonos3LanguageModel model, Zonos3Sampler sampler, Zonos3Config config) {
        this.model = model;
        this.sampler = sampler;
        this.config = config;
    }

    /**
     * @param prompt      the built prompt; its condition branch supplies the rows
     * @param cfgScale    speaker guidance scale, {@code 1} to run the condition branch alone
     * @param maxNewFrames limit on generation, or zero to use the remaining context
     * @param cancelled   cancellation aborts sampling without flushing pending frames
     * @param take        receives the same delayed rows in either delivery mode
     * @return the number of complete codec frames delivered
     */
    int generate(
            Zonos3Prompt prompt,
            double cfgScale,
            Zonos3Sampler.Settings sampling,
            long seed,
            int maxNewFrames,
            BooleanSupplier cancelled,
            HiddenSteering steering,
            Zonos3Take take
    ) throws OrtException {
        if (prompt == null) {
            throw new IllegalArgumentException("a prompt is required");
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
        // The condition branch is always at least as long as the optional guidance branch.
        int capacity = lm.maxSequenceLength() - promptHeight;
        int budget = maxNewFrames <= 0 ? capacity : Math.min(maxNewFrames, capacity);
        if (budget <= 0) {
            throw new IllegalArgumentException(
                    "the prompt leaves no room to generate: " + promptHeight + " rows of " + lm.maxSequenceLength());
        }

        checkCancelled(cancelled, 0);
        try (Zonos3LanguageModel.State condState = model.newState();
             Zonos3LanguageModel.State twinState = guided ? model.newState() : null) {
            float[][] logits = step(condState, prompt.cond(), prompt.cond().rows(), 0, null);
            float[][] twinLogits = guided
                    ? step(twinState, prompt.twin(), prompt.twin().rows(), 0, null) : null;
            int condRow = prompt.cond().height();
            int twinRow = prompt.hasTwin() ? prompt.twin().height() : 0;

            boolean coldStart = hasNoAudioPrefix(prompt.cond().rows(), codebooks, pad);
            // Only generated rows participate in the repetition penalty. The sampler reads their occupied suffix
            // as a set, so fill from the right and overwrite the oldest slot when the window wraps.
            int[][] history = new int[Math.min(budget, sampling.repetitionWindow())][];
            int generated = 0;
            while (generated < budget) {
                checkCancelled(cancelled, generated);
                float[][] mixed = mix(logits, twinLogits, cfgScale, guided);
                int[] row = sampler.nextRow(mixed, sampling, history, generated,
                        lm.codebookSize(), pad, endOfAudio, lm.textVocab(), uniforms);
                if (coldStart && generated < codebooks - 1) {
                    // The delay triangle of a prompt with no audio prefix would otherwise start mid-frame.
                    for (int book = generated + 1; book < codebooks; book++) {
                        row[book] = pad;
                    }
                }
                if (history.length > 0) {
                    history[history.length - 1 - (generated % history.length)] = row;
                }
                generated++;
                if (take.append(row)) {
                    budget = Math.min(budget, generated + codebooks);
                }
                checkCancelled(cancelled, generated);
                if (generated == budget) {
                    break;
                }
                float[] hiddenDelta = steering == null ? null : steering.at(generated);
                logits = step(condState, prompt.cond(), new int[][]{row}, condRow++, hiddenDelta);
                if (guided) {
                    twinLogits = step(twinState, prompt.twin(), new int[][]{row}, twinRow++, hiddenDelta);
                }
            }
        }
        return take.finish();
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

    private static void checkCancelled(BooleanSupplier cancelled, int generated) {
        if (cancelled != null && cancelled.getAsBoolean()) {
            throw new Zonos3GenerationCancelledException(generated);
        }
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
}
