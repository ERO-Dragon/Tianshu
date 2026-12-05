package com.rheinmetal.tianshu.weaving.service;

import java.io.IOException;
import java.io.InputStream;
import java.util.Objects;

/** Reads a known file segment, or enforces a maximum on a response of unknown length. */
final class ByteWindowInputStream extends InputStream {
    private final InputStream input;
    private long remaining;
    private final boolean verifyEnd;

    private ByteWindowInputStream(InputStream input, long size, boolean verifyEnd) {
        this.input = input;
        this.remaining = size;
        this.verifyEnd = verifyEnd;
    }

    static InputStream segment(InputStream input, long length) {
        return new ByteWindowInputStream(input, length, false);
    }

    static InputStream response(InputStream input, int limit) {
        return new ByteWindowInputStream(input, limit, true);
    }

    private int end() throws IOException {
        if (verifyEnd && input.read() != -1) throw new IllegalStateException("REMOTE_LLM_RESPONSE_TOO_LARGE");
        return -1;
    }

    @Override
    public void close() throws IOException {
        input.close();
    }

    @Override
    public int read() throws IOException {
        if (remaining == 0) return end();
        int value = input.read();
        if (value >= 0) remaining--;
        return value;
    }

    @Override
    public int read(byte[] bytes, int offset, int length) throws IOException {
        Objects.checkFromIndexSize(offset, length, bytes.length);
        if (length == 0) return 0;
        if (remaining == 0) return end();
        int count = input.read(bytes, offset, (int) Math.min(length, remaining));
        if (count > 0) remaining -= count;
        return count;
    }
}
