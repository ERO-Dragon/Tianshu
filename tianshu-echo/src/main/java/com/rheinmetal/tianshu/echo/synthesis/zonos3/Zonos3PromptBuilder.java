package com.rheinmetal.tianshu.echo.synthesis.zonos3;

import java.util.Arrays;

/**
 * Builds the row layout the language model reads.
 *
 * <p>The layout is the release's, and its shape is load-bearing rather than cosmetic:</p>
 *
 * <pre>
 *   [ speaker row ][ reference prefix ][ condition rows ][ BOS text EOS ][ silence prefill ]
 * </pre>
 *
 * <p>Audio rows are <em>sheared</em>: row {@code r} carries codebook {@code j} of frame {@code r - j}, so a codebook
 * only sees its own past through the offset the model was trained with. Writing the codes unshifted produces audio of
 * the right length that sounds wrong, which is why the shear lives here and not in the caller.</p>
 */
public final class Zonos3PromptBuilder {
    private final Zonos3Config config;
    private final Zonos3Tokenizer tokenizer;

    public Zonos3PromptBuilder(Zonos3Config config, Zonos3Tokenizer tokenizer) {
        this.config = config;
        this.tokenizer = tokenizer;
    }

    /**
     * @param text                  the text to speak, already normalised by the caller
     * @param speakerEmbedding      speaker vector from an encoded recording or a built-in voice, or {@code null}
     * @param referenceCodes        codec codes of a reference clip, or {@code null}
     * @param conditionIds          one bucket per configured condition name, or {@code null}
     * @param silencePrefillFrames  trailing silence rows; {@code config.generation().silencePrefillFrames()} is the
     *                              release's default and {@code 0} disables the prefill
     * @param speakerCfg            whether to also build the classifier-free twin branch
     */
    public Zonos3Prompt build(
            String text,
            float[] speakerEmbedding,
            int[][] referenceCodes,
            int[] conditionIds,
            int silencePrefillFrames,
            boolean speakerCfg
    ) {
        Zonos3Config.LanguageModel lm = config.lm();
        int codebooks = lm.codebooks();
        int width = lm.width();
        int pad = lm.audioPadId();
        int textPad = lm.textVocab();

        if (text == null) {
            throw new IllegalArgumentException("text must not be null");
        }
        if (silencePrefillFrames < 0 || silencePrefillFrames > config.generation().silencePrefillMaxFrames()) {
            throw new IllegalArgumentException("silencePrefillFrames must be in [0, "
                    + config.generation().silencePrefillMaxFrames() + "]: " + silencePrefillFrames);
        }
        int[] conditions = validateConditions(conditionIds);
        float[] speaker = validateSpeaker(speakerEmbedding);
        int[][] reference = validateReference(referenceCodes);

        int[][] rows = textRows(text);
        int[][] silence = silenceRows(silencePrefillFrames);
        if (silence.length > 0) {
            rows = concatenate(rows, silence);
        }

        int conditionCount = conditions == null ? 0 : conditions.length;
        int[][] blank = blankRow();
        if (conditionCount > 0) {
            rows = concatenate(repeat(blank, conditionCount), rows);
        }

        int prefix = 0;
        if (reference != null) {
            prefix = reference.length + codebooks - 1;
            int[][] delayed = new int[prefix][width];
            fill(delayed, textPad);
            int[][] sheared = shear(reference, pad, prefix);
            for (int row = 0; row < prefix; row++) {
                System.arraycopy(sheared[row], 0, delayed[row], 0, codebooks);
            }
            rows = concatenate(delayed, rows);
        }
        if (speaker != null) {
            rows = concatenate(blank, rows);
        }

        int lead = prefix + (speaker != null ? 1 : 0);
        Zonos3Prompt.Branch condBranch = new Zonos3Prompt.Branch(
                rows, speaker, conditionCount > 0 ? lead : -1, conditions);

        Zonos3Prompt.Branch twin = null;
        if (speakerCfg) {
            if (speaker != null && prefix > 0) {
                throw new IllegalArgumentException(
                        "speaker guidance needs either a speaker vector or a reference prefix, not both");
            }
            int[][] twinRows = new int[rows.length - lead][];
            for (int row = 0; row < twinRows.length; row++) {
                twinRows[row] = Arrays.copyOf(rows[lead + row], width);
            }
            int[] unknown = null;
            if (conditionCount > 0) {
                // The twin answers "what would this sound like with nothing asked for", so every bucket is unknown.
                unknown = new int[conditionCount];
                for (int index = 0; index < conditionCount; index++) {
                    unknown[index] = lm.unknownBucket(index);
                }
            }
            twin = new Zonos3Prompt.Branch(twinRows, null, conditionCount > 0 ? 0 : -1, unknown);
        }
        return new Zonos3Prompt(condBranch, twin, silence);
    }

    /** Rows {@code [tokens][codebooks + 1]}: every codebook padded, the text stream carrying the ids. */
    private int[][] textRows(String text) {
        int[] ids = tokenizer.encode(text);
        int codebooks = config.lm().codebooks();
        int[][] rows = new int[ids.length][config.lm().width()];
        fill(rows, config.lm().audioPadId());
        for (int row = 0; row < ids.length; row++) {
            rows[row][codebooks] = ids[row];
        }
        return rows;
    }

    /** The silence prefill: the checkpoint's silence frame, sheared so every codebook keeps its delay. */
    private int[][] silenceRows(int frames) {
        if (frames == 0) {
            return new int[0][];
        }
        int codebooks = config.lm().codebooks();
        int[] frame = config.generation().silenceFrame();
        if (frame.length != codebooks) {
            throw new IllegalStateException(
                    "the checkpoint's silence frame has " + frame.length + " codes for " + codebooks + " codebooks");
        }
        int[][] repeated = new int[frames][codebooks];
        for (int row = 0; row < frames; row++) {
            System.arraycopy(frame, 0, repeated[row], 0, codebooks);
        }
        int[][] sheared = shear(repeated, config.lm().audioPadId(), frames);
        int[][] rows = new int[frames][config.lm().width()];
        fill(rows, config.lm().textVocab());
        for (int row = 0; row < frames; row++) {
            System.arraycopy(sheared[row], 0, rows[row], 0, codebooks);
        }
        return rows;
    }

    /**
     * Delays the codebooks: out{@code [r][j]} is code {@code j} of frame {@code r - j}, padding outside the clip.
     */
    static int[][] shear(int[][] codes, int pad, int length) {
        if (codes.length == 0) {
            throw new IllegalArgumentException("cannot shear an empty code matrix");
        }
        int frames = codes.length;
        int codebooks = codes[0].length;
        int[][] out = new int[length][codebooks];
        fill(out, pad);
        for (int book = 0; book < codebooks; book++) {
            int end = Math.min(length, frames + book);
            for (int row = book; row < end; row++) {
                out[row][book] = codes[row - book][book];
            }
        }
        return out;
    }

    private int[] validateConditions(int[] conditionIds) {
        if (conditionIds == null) {
            return null;
        }
        var names = config.lm().conditionNames();
        if (conditionIds.length != names.size()) {
            throw new IllegalArgumentException(
                    "expected " + names.size() + " condition buckets in the order " + names
                            + ", got " + conditionIds.length);
        }
        for (int index = 0; index < conditionIds.length; index++) {
            int bucket = conditionIds[index];
            int limit = config.lm().unknownBucket(index);
            if (bucket < 0 || bucket > limit) {
                throw new IllegalArgumentException(
                        "condition " + names.get(index) + " must be in [0, " + limit + "]: " + bucket);
            }
        }
        return Arrays.copyOf(conditionIds, conditionIds.length);
    }

    private float[] validateSpeaker(float[] speakerEmbedding) {
        if (speakerEmbedding == null) {
            return null;
        }
        int dimension = config.lm().speakerDimension();
        if (speakerEmbedding.length != dimension) {
            throw new IllegalArgumentException(
                    "the speaker vector has " + speakerEmbedding.length + " values, expected " + dimension);
        }
        for (float value : speakerEmbedding) {
            if (!Float.isFinite(value)) {
                throw new IllegalArgumentException("the speaker vector holds a non-finite value");
            }
        }
        return Arrays.copyOf(speakerEmbedding, speakerEmbedding.length);
    }

    private int[][] validateReference(int[][] referenceCodes) {
        if (referenceCodes == null) {
            return null;
        }
        int codebooks = config.lm().codebooks();
        if (referenceCodes.length == 0) {
            throw new IllegalArgumentException(
                    "reference codes must be a non-empty [frames, " + codebooks + "] matrix");
        }
        int frames = Math.min(referenceCodes.length, config.lm().referenceMaxFrames());
        int[][] codes = new int[frames][codebooks];
        for (int frame = 0; frame < frames; frame++) {
            if (referenceCodes[frame] == null || referenceCodes[frame].length != codebooks) {
                throw new IllegalArgumentException("reference frame " + frame + " does not hold " + codebooks + " codes");
            }
            for (int book = 0; book < codebooks; book++) {
                int code = referenceCodes[frame][book];
                if (code < 0 || code >= config.lm().codebookSize()) {
                    throw new IllegalArgumentException("reference frame " + frame + " codebook " + book
                            + " is out of range: " + code);
                }
                codes[frame][book] = code;
            }
        }
        return codes;
    }

    private int[][] blankRow() {
        int[][] row = new int[1][config.lm().width()];
        fill(row, config.lm().audioPadId());
        row[0][config.lm().codebooks()] = config.lm().textVocab();
        return row;
    }

    private static int[][] repeat(int[][] rows, int times) {
        int[][] out = new int[rows.length * times][];
        for (int index = 0; index < out.length; index++) {
            out[index] = Arrays.copyOf(rows[index % rows.length], rows[0].length);
        }
        return out;
    }

    private static int[][] concatenate(int[][] first, int[][] second) {
        int[][] out = new int[first.length + second.length][];
        System.arraycopy(first, 0, out, 0, first.length);
        System.arraycopy(second, 0, out, first.length, second.length);
        return out;
    }

    private static void fill(int[][] rows, int value) {
        for (int[] row : rows) {
            Arrays.fill(row, value);
        }
    }
}
