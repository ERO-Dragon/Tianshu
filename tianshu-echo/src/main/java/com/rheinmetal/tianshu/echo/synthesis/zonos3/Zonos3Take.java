package com.rheinmetal.tianshu.echo.synthesis.zonos3;

import ai.onnxruntime.OrtException;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * Turns the delayed rows of one generation into blocks of complete, playable codec frames.
 *
 * <p>Column {@code j} of row {@code r} belongs to frame {@code r - j}. Once the last codebook for a frame
 * has arrived, every later stop token necessarily belongs to a later frame. Both delivery modes can therefore
 * use the same cut, even when the first observed stop is superseded by an earlier aligned stop.</p>
 */
final class Zonos3Take {
    @FunctionalInterface
    interface Decoder {
        void decode(int[][] codes) throws OrtException;
    }

    private final List<int[]> rows = new ArrayList<>();
    private final int prefixRows;
    private final int codebooks;
    private final int stopToken;
    private final int blockFrames;
    private final Decoder decoder;
    private final int start;
    private boolean finished;
    private int next;
    private int end = Integer.MAX_VALUE;

    /** A block size of zero holds all frames until the generator finishes. */
    Zonos3Take(int[][] prefill, int overlapFrames, int codebooks, int stopToken, int blockFrames, Decoder decoder) {
        if (codebooks <= 0 || overlapFrames < 0 || blockFrames < 0) {
            throw new IllegalArgumentException("invalid codebook count, prefill overlap or decode block size");
        }
        Objects.requireNonNull(prefill, "prefill");
        this.codebooks = codebooks;
        this.stopToken = stopToken;
        this.blockFrames = blockFrames;
        this.decoder = Objects.requireNonNull(decoder);
        prefixRows = prefill.length;
        start = Math.max(0, prefixRows - overlapFrames);
        next = start;
        for (int index = start; index < prefixRows; index++) {
            if (prefill[index] == null || prefill[index].length < codebooks) {
                throw new IllegalArgumentException("prefill row " + index + " has fewer than " + codebooks + " codes");
            }
            rows.add(Arrays.copyOf(prefill[index], codebooks));
        }
    }

    /** Returns whether a stop token has been seen, so generation can run out the delayed codebooks. */
    boolean append(int[] row) throws OrtException {
        if (finished) {
            throw new IllegalStateException("cannot append to a finished ZONOS3 take");
        }
        int index = next + rows.size();
        if (row == null || row.length < codebooks) {
            throw new IllegalArgumentException("a generated row must contain all " + codebooks + " codebooks");
        }
        for (int book = codebooks - 1; book >= 0; book--) {
            if (row[book] == stopToken) {
                end = Math.min(end, Math.max(0, index - book));
                break;
            }
        }
        rows.add(Arrays.copyOf(row, codebooks));
        while (blockFrames > 0 && ready() >= blockFrames) {
            emit(blockFrames);
        }
        return end != Integer.MAX_VALUE;
    }

    /** Called only on successful completion. Incomplete rows at the generation limit are discarded. */
    int finish() throws OrtException {
        if (finished) {
            return next - start;
        }
        int tail = ready();
        if (tail > 0) {
            emit(tail);
        }
        finished = true;
        return next - start;
    }

    private int ready() {
        int limit = Math.min(end, next + rows.size() - (codebooks - 1));
        // Never release just the prefill, even when it spans several full blocks.
        return limit > prefixRows ? limit - next : 0;
    }

    private void emit(int frames) throws OrtException {
        int[][] codes = new int[frames][codebooks];
        for (int frame = 0; frame < frames; frame++) {
            for (int book = 0; book < codebooks; book++) {
                codes[frame][book] = rows.get(frame + book)[book];
            }
        }
        decoder.decode(codes);
        rows.subList(0, frames).clear();
        next += frames;
    }
}
