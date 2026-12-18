package com.rheinmetal.tianshu.echo.voice;

import com.rheinmetal.tianshu.echo.voice.TtsVoiceRecorder.Result.Status;

import javax.sound.sampled.AudioFileFormat;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.TargetDataLine;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

/** A panel owns one recorder. Only its IO task touches the microphone and voice directory. */
public final class TtsVoiceRecorder implements AutoCloseable {
    private static final AudioFormat FORMAT = new AudioFormat(16_000, 16, 1, true, false);
    private static final long DEVICE_TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(3);

    private final TaskExecutor executor;
    private final Microphone microphone;
    private Recording active;
    private boolean closed;

    public TtsVoiceRecorder(Executor executor) {
        this(adapt(executor), AudioSystem::getTargetDataLine);
    }

    TtsVoiceRecorder(Executor executor, Microphone microphone) {
        this(adapt(executor), microphone);
    }

    private static TaskExecutor adapt(Executor executor) {
        Objects.requireNonNull(executor);
        return (task, beforeStartFailure) -> {
            try {
                executor.execute(task);
            } catch (RuntimeException rejected) {
                beforeStartFailure.accept(Status.FAILED);
            }
        };
    }

    public TtsVoiceRecorder(TaskExecutor executor) {
        this(executor, AudioSystem::getTargetDataLine);
    }

    TtsVoiceRecorder(TaskExecutor executor, Microphone microphone) {
        this.executor = Objects.requireNonNull(executor);
        this.microphone = Objects.requireNonNull(microphone);
    }

    public synchronized boolean isRecording() {
        return active != null;
    }

    /** Capture until stop or the model limit. Save only samples accepted by the reference checker. */
    public CompletableFuture<Result> start(Path directory, double maxSeconds) {
        Objects.requireNonNull(directory);
        if (!TtsReferenceAudioCheck.validMaximum(maxSeconds)) {
            return CompletableFuture.completedFuture(Result.rejected(TtsReferenceAudioCheck.invalid()));
        }
        Recording recording = new Recording();
        synchronized (this) {
            if (closed) return CompletableFuture.completedFuture(Result.of(Status.CANCELLED));
            if (active != null) return CompletableFuture.completedFuture(Result.of(Status.BUSY));
            active = recording;
        }
        try {
            executor.execute(() -> capture(recording, directory, maxSeconds),
                    status -> finish(recording, Result.of(status)));
        } catch (RuntimeException rejected) {
            finish(recording, Result.of(Status.FAILED));
        }
        return recording.completion;
    }

    public boolean stop() {
        return stop(false);
    }

    public boolean cancel() {
        return stop(true);
    }

    private boolean stop(boolean discard) {
        Recording recording;
        synchronized (this) {
            recording = active;
            if (recording == null) return false;
            if (discard) recording.cancelled = true;
            recording.stop.countDown();
            if (recording.started) return true;
            // A queued task can be dropped on shutdown. Settle it here and prevent it taking
            // ownership of the microphone if the executor does eventually run it.
            active = null;
        }
        recording.completion.complete(discard ? Result.of(Status.CANCELLED) : Result.empty());
        return true;
    }

    @Override
    public void close() {
        synchronized (this) {
            closed = true;
        }
        cancel();
    }

    private void capture(Recording recording, Path directory, double maxSeconds) {
        synchronized (this) {
            if (active != recording) return;
            recording.started = true;
        }
        Result result = Result.of(Status.FAILED);
        try {
            int frames = (int) (maxSeconds * FORMAT.getSampleRate());
            byte[] pcm = new byte[frames * FORMAT.getFrameSize()];
            int bytes;
            try {
                bytes = readMicrophone(recording, pcm);
            } catch (IllegalArgumentException unsupported) {
                result = Result.of(Status.UNSUPPORTED_CAPTURE);
                return;
            } catch (LineUnavailableException | SecurityException unavailable) {
                result = Result.of(Status.DEVICE_UNAVAILABLE);
                return;
            }
            if (!recording.cancelled && !Thread.currentThread().isInterrupted()) {
                result = save(recording, directory, pcm, bytes, maxSeconds);
            } else {
                result = Result.of(Status.CANCELLED);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            result = Result.of(Status.CANCELLED);
        } catch (CancellationException cancelled) {
            result = Result.of(Status.CANCELLED);
        } catch (IOException | RuntimeException failure) {
            result = Result.of(Status.FAILED);
        } finally {
            finish(recording, result);
        }
    }

    private int readMicrophone(Recording recording, byte[] pcm) throws LineUnavailableException, InterruptedException {
        if (recording.stop.getCount() == 0) return 0;
        int offset = 0;
        try (TargetDataLine line = microphone.acquire(FORMAT)) {
            line.open(FORMAT);
            if (recording.stop.getCount() == 0) return 0;
            line.start();
            long start = System.nanoTime();
            long lastProgress = start;
            long durationNanos = (long) (pcm.length * 1.0e9 / FORMAT.getFrameSize() / FORMAT.getFrameRate());
            while (offset < pcm.length && recording.stop.getCount() != 0) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                long now = System.nanoTime();
                if (now - start > durationNanos + DEVICE_TIMEOUT_NANOS || now - lastProgress > DEVICE_TIMEOUT_NANOS) {
                    throw new LineUnavailableException("microphone timed out delivering frames");
                }
                int available = Math.min(line.available(), pcm.length - offset);
                available -= available % FORMAT.getFrameSize();
                if (available <= 0) {
                    // Only read frames already buffered by the mixer. A missing or stalled device
                    // must not tie up an IO task or require a blocking line.close() on the UI thread.
                    recording.stop.await(10, TimeUnit.MILLISECONDS);
                    continue;
                }
                int count = line.read(pcm, offset, available);
                if (count <= 0 || count % FORMAT.getFrameSize() != 0) {
                    throw new LineUnavailableException("microphone returned incomplete PCM frames");
                }
                offset += count;
                lastProgress = System.nanoTime();
            }
        }
        return offset;
    }

    private static Result save(Recording recording, Path directory, byte[] pcm, int bytes, double maxSeconds)
            throws IOException {
        if (bytes == 0) return Result.empty();
        Files.createDirectories(directory);
        Path staging = Files.createTempFile(directory, ".voice-recording-", ".tmp");
        try {
            try (AudioInputStream input = new AudioInputStream(new ByteArrayInputStream(pcm, 0, bytes),
                    FORMAT, bytes / FORMAT.getFrameSize())) {
                AudioSystem.write(input, AudioFileFormat.Type.WAVE, staging.toFile());
            }
            var check = TtsReferenceAudioCheck.inspect(staging, maxSeconds, () -> recording.cancelled);
            if (!check.usable()) return Result.rejected(check);
            Path target = directory.resolve("voice-" + UUID.randomUUID() + ".wav");
            try {
                Files.move(staging, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(staging, target);
            }
            return new Result(target, check, Status.SAVED);
        } finally {
            Files.deleteIfExists(staging);
        }
    }

    private void finish(Recording recording, Result result) {
        // Detaching the job linearises completion with cancel(), including a cancel racing the move.
        synchronized (this) {
            if (active != recording) return;
            active = null;
        }
        if (recording.cancelled || Thread.currentThread().isInterrupted()) {
            if (result.file() != null) {
                try {
                    Files.deleteIfExists(result.file());
                } catch (IOException | SecurityException failure) {
                    recording.completion.completeExceptionally(failure);
                    return;
                }
            }
            result = Result.of(Status.CANCELLED);
        }
        recording.completion.complete(result);
    }

    @FunctionalInterface
    interface Microphone {
        TargetDataLine acquire(AudioFormat format) throws LineUnavailableException;
    }

    @FunctionalInterface
    public interface TaskExecutor {
        /** Calls exactly one of task or beforeStartFailure when a task never enters its body. */
        void execute(Runnable task, java.util.function.Consumer<Result.Status> beforeStartFailure);
    }

    private static final class Recording {
        final CompletableFuture<Result> completion = new CompletableFuture<>();
        final CountDownLatch stop = new CountDownLatch(1);
        boolean started;
        volatile boolean cancelled;
    }

    public record Result(Path file, TtsReferenceAudioCheck.Inspection inspection, Status status) {
        public enum Status {
            SAVED, REJECTED, CANCELLED, BUSY, UNSUPPORTED_CAPTURE, DEVICE_UNAVAILABLE, FAILED
        }

        public boolean successful() {
            return status == Status.SAVED;
        }

        private static Result of(Status status) {
            return new Result(null, null, status);
        }

        private static Result empty() {
            return rejected(new TtsReferenceAudioCheck.Inspection(0, TtsReferenceAudioCheck.Quality.TOO_SHORT));
        }

        private static Result rejected(TtsReferenceAudioCheck.Inspection inspection) {
            return new Result(null, inspection, Status.REJECTED);
        }
    }
}
