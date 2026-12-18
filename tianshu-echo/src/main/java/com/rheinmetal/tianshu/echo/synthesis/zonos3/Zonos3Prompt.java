package com.rheinmetal.tianshu.echo.synthesis.zonos3;

/**
 * The rows one request conditions the language model on.
 *
 * <p>A row is one time step of every codebook plus the text stream, so the prompt is a left-to-right script: an
 * optional reference prefix (the model continues a voice it has just heard), an optional speaker row, the condition
 * rows, the text itself, and the silence prefill that gives generation a running start.</p>
 *
 * @param cond   the branch that carries the speaker and the condition buckets
 * @param twin   the speaker-CFG twin, or {@code null} when guidance is off; it shares the rows from the speaker row on
 *               but carries neither the speaker vector nor the requested buckets, which is what classifier-free
 *               guidance compares against
 * @param silence the trailing silence prefill rows (may be empty)
 */
public record Zonos3Prompt(Branch cond, Branch twin, int[][] silence) {
    /**
     * One branch of the prompt and the per-row conditioning the graph needs.
     *
     * @param rows            {@code [rows][codebooks + 1]} ids
     * @param speakerVector   the 192-value speaker row, or {@code null}
     * @param conditionStart  the row the first condition bucket sits on, or {@code -1} when there are none
     * @param conditionIds    one bucket per condition name, in the checkpoint's order, or {@code null}
     */
    public record Branch(int[][] rows, float[] speakerVector, int conditionStart, int[] conditionIds) {
        public Branch {
            if (rows == null || rows.length == 0) {
                throw new IllegalArgumentException("a prompt branch needs at least one row");
            }
            if (speakerVector != null && speakerVector.length == 0) {
                throw new IllegalArgumentException("the speaker vector is empty");
            }
            if (conditionIds != null && conditionStart < 0) {
                throw new IllegalArgumentException("condition buckets need the row they start on");
            }
        }

        public boolean hasSpeaker() {
            return speakerVector != null;
        }

        public boolean hasConditions() {
            return conditionIds != null;
        }

        public int height() {
            return rows.length;
        }
    }

    public Zonos3Prompt {
        silence = silence == null ? new int[0][] : silence;
        if (twin != null && twin.height() > cond.height()) {
            throw new IllegalArgumentException("the speaker-CFG twin cannot be longer than the condition branch");
        }
    }

    public boolean hasTwin() {
        return twin != null;
    }
}
