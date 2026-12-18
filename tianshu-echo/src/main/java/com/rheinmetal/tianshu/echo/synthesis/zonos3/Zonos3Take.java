package com.rheinmetal.tianshu.echo.synthesis.zonos3;

import java.util.Arrays;

/**
 * Cuts the generated rows back to the frames the vocoder decodes.
 *
 * <p>Generation runs past the last word on purpose: every codebook stops with its own end-of-audio token, and those
 * arrive a few frames apart, so the frames before the earliest candidate are kept and the rest is dropped. The
 * codebooks also lag each other in the prompt, which is why the kept rows are un-sheared here rather than by the
 * caller.</p>
 *
 * @param codes the frames to decode, {@code [frames][codebooks]}, possibly empty
 * @param start the frame index {@code codes} begins at inside the buffered history
 */
public record Zonos3Take(int[][] codes, int start) {
    /**
     * @param rows          the generated rows, {@code [rows][codebooks + 1]}
     * @param endOfAudio    the aligned end-of-audio frame the loop found, or {@code -1} for none
     * @param prefill       the silence prefill rows prepended to the history, or {@code null}
     * @param overlapFrames how many prefill frames the take may start inside
     */
    public static Zonos3Take take(
            int[][] rows,
            int endOfAudio,
            int[][] prefill,
            int overlapFrames,
            int codebooks,
            int pad,
            int endOfAudioToken
    ) {
        int prefixRows = prefill == null ? 0 : prefill.length;
        int[][] buffer = new int[prefixRows + rows.length][codebooks];
        for (int row = 0; row < prefixRows; row++) {
            System.arraycopy(prefill[row], 0, buffer[row], 0, codebooks);
        }
        for (int row = 0; row < rows.length; row++) {
            System.arraycopy(rows[row], 0, buffer[prefixRows + row], 0, codebooks);
        }

        int end = -1;
        if (endOfAudio >= 0) {
            end = Math.max(0, endOfAudio) + prefixRows;
        }
        for (int row = 0; row < rows.length; row++) {
            int lastStop = -1;
            for (int book = 0; book < codebooks; book++) {
                if (rows[row][book] == endOfAudioToken) {
                    lastStop = book;
                }
            }
            if (lastStop >= 0) {
                int candidate = Math.max(0, prefixRows + row - lastStop);
                end = end < 0 ? candidate : Math.min(end, candidate);
            }
        }

        int target = buffer.length - (codebooks - 1);
        if (end >= 0) {
            target = Math.min(target, end);
        }
        int start = prefixRows - Math.min(overlapFrames, prefixRows);
        if (target <= prefixRows) {
            return new Zonos3Take(new int[0][], start);
        }
        return new Zonos3Take(undelay(buffer, start, target, codebooks, pad), start);
    }

    /**
     * The frames {@code [start, end)} of the sheared buffer: column {@code j} of frame {@code r} is row
     * {@code r + j}'s code for codebook {@code j}, so the delay comes back out here.
     */
    static int[][] undelay(int[][] buffer, int start, int end, int codebooks, int pad) {
        int from = Math.max(0, Math.min(start, buffer.length));
        int rows = Math.min(end + codebooks - 1, buffer.length) - from;
        if (rows <= 0) {
            return new int[0][];
        }
        int[][] delayed = new int[rows][codebooks];
        for (int[] row : delayed) {
            Arrays.fill(row, pad);
        }
        for (int book = 0; book < codebooks; book++) {
            for (int row = 0; row + book < rows; row++) {
                delayed[row][book] = buffer[from + row + book][book];
            }
        }
        int frames = Math.min(end - start, rows);
        return frames >= rows ? delayed : Arrays.copyOf(delayed, Math.max(0, frames));
    }
}
