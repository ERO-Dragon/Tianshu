package com.rheinmetal.tianshu.echo.playback;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

public final class TtsPreviewAudioQueue {
    private final TtsPreviewPlaybackPolicy policy;
    private final long capacityBytes;
    private final ArrayDeque<byte[]> chunks = new ArrayDeque<>();
    private long bufferedBytes;
    private boolean finished;
    private boolean cancelled;

    public TtsPreviewAudioQueue(TtsPreviewPlaybackPolicy policy) {
        this.policy = Objects.requireNonNull(policy, "policy");
        this.capacityBytes = Math.max(1L, (policy.maxQueueMillis() * policy.sampleRate() + 999L) / 1000L) * Short.BYTES;
    }

    /** Returns bytes admitted from a non-null chunk, or zero at end of input, on timeout,
     * interruption, cancellation, or after the queue has finished. */
    public synchronized int offer(byte[] audio, int offset, Duration timeout, BooleanSupplier cancellation) {
        Objects.checkFromIndexSize(offset, 0, audio.length);
        if (offset == audio.length) {
            return 0;
        }
        long deadline = System.nanoTime() + timeout.toNanos();
        while (bufferedBytes == capacityBytes && !terminal() && !cancellation.getAsBoolean()) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0L) {
                return 0;
            }
            try {
                TimeUnit.NANOSECONDS.timedWait(this, remaining);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return 0;
            }
        }
        if (terminal() || cancellation.getAsBoolean()) {
            return 0;
        }
        int count = (int) Math.min(audio.length - offset, capacityBytes - bufferedBytes);
        if (count > 0) {
            chunks.addLast(count == audio.length ? audio : Arrays.copyOfRange(audio, offset, offset + count));
            bufferedBytes += count;
        }
        return count;
    }

    public synchronized Poll poll() {
        byte[] audio = chunks.pollFirst();
        if (audio != null) {
            bufferedBytes -= audio.length;
            notifyAll();
            return new Poll(PollResult.AUDIO, audio);
        }
        return new Poll(finished ? PollResult.FINISHED : PollResult.EMPTY, null);
    }

    public synchronized long bufferedMillis() {
        return policy.bytesToMillis(bufferedBytes);
    }

    public long audioDurationMillis(long bytes) {
        return policy.bytesToMillis(bytes);
    }

    public synchronized boolean canStart() {
        return policy.shouldStart(bufferedMillis(), finished);
    }

    public synchronized void finish() {
        finished = true;
        notifyAll();
    }

    public synchronized void cancel() {
        cancelled = true;
        chunks.clear();
        bufferedBytes = 0L;
        notifyAll();
    }

    private boolean terminal() {
        return finished || cancelled;
    }

    public enum PollResult { AUDIO, EMPTY, FINISHED }

    public record Poll(PollResult result, byte[] audio) {
    }
}
