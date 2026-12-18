package com.rheinmetal.tianshu.echo;

import com.rheinmetal.tianshu.api.IGameEnvironment;
import com.rheinmetal.tianshu.echo.settings.EchoConfiguration;
import com.rheinmetal.tianshu.echo.voice.TtsVoiceRecorder;
import com.rheinmetal.tianshu.protocol.runtime.ExecutionLane;
import com.rheinmetal.tianshu.protocol.runtime.ModuleExecutionAccess;
import com.rheinmetal.tianshu.protocol.runtime.ProtocolTaskHandle;
import com.rheinmetal.tianshu.protocol.runtime.ProtocolTaskSpec;
import com.rheinmetal.tianshu.protocol.runtime.ProtocolTaskState;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

public class TtsVoiceLibraryService {
    /** A voice sample is a prompt, not an asset collection: anything this large is a wrong file. */
    private static final long MAX_VOICE_SAMPLE_BYTES = 64L * 1024 * 1024;

    private final IGameEnvironment env;
    private final EchoConfiguration config;
    private final ModuleExecutionAccess execution;
    private final Object refreshLock = new Object();
    private RefreshBatch queuedRefresh;
    private final AtomicReference<List<String>> voiceSamples = new AtomicReference<>(List.of());

    private boolean bundledSamplesInstalled;

    public TtsVoiceLibraryService(IGameEnvironment env, EchoConfiguration config, ModuleExecutionAccess execution) {
        this.env = env;
        this.config = config;
        this.execution = execution;
        refreshVoiceSamplesAsync(null);
    }

    public List<String> voiceSamples() {
        return voiceSamples.get();
    }

    public void refreshVoiceSamplesAsync(Runnable completion) {
        RefreshBatch batch;
        synchronized (refreshLock) {
            if (queuedRefresh != null && queuedRefresh.pending()) {
                if (completion != null) queuedRefresh.callbacks.add(completion);
                return;
            }
            batch = new RefreshBatch();
            // A task cancelled or rejected after admission never ran its body. Carry its waiters
            // into this fresh scan rather than letting a dead handle block the library forever.
            if (queuedRefresh != null) batch.callbacks.addAll(queuedRefresh.callbacks);
            if (completion != null) batch.callbacks.add(completion);
            queuedRefresh = batch;
        }
        try {
            batch.handle = submit("refresh", 1, () -> {
                if (batch.claimed.compareAndSet(false, true)) runRefresh(batch, true);
            });
            batch.handle.settlement().whenComplete((state, failure) -> {
                if (state != ProtocolTaskState.COMPLETED && batch.claimed.compareAndSet(false, true)) {
                    runRefresh(batch, false);
                }
            });
        } catch (RejectedExecutionException rejected) {
            runRefresh(batch, false);
        }
    }

    private static final class RefreshBatch {
        final List<Runnable> callbacks = new ArrayList<>();
        final AtomicBoolean claimed = new AtomicBoolean();
        volatile ProtocolTaskHandle handle;

        boolean pending() {
            return handle == null || !handle.isDone();
        }
    }

    private void runRefresh(RefreshBatch batch, boolean accepted) {
        // Only requests made before this scan started can share its snapshot. A WAV published
        // during the scan must schedule the next scan even if it has no completion callback.
        synchronized (refreshLock) {
            if (queuedRefresh != batch) return;
            queuedRefresh = null;
        }
        try {
            if (accepted) refreshVoiceSamples();
        } finally {
            for (Runnable callback : batch.callbacks) {
                try {
                    callback.run();
                } catch (RuntimeException exception) {
                    env.error("tts.voice_library.refresh_callback_failed", exception);
                }
            }
        }
    }

    public void importVoiceSampleAsync(Path source, Consumer<String> completion) {
        try {
            AtomicBoolean claimed = new AtomicBoolean();
            ProtocolTaskHandle handle = submit("import", 2, () -> {
                if (!claimed.compareAndSet(false, true)) return;
                String imported = "";
                try {
                    imported = importVoiceSample(source);
                    refreshVoiceSamples();
                } catch (RuntimeException failure) {
                    env.error("tts.voice_library.import_failed", failure);
                }
                if (completion != null) completion.accept(imported);
            });
            handle.settlement().whenComplete((state, failure) -> {
                if (state != ProtocolTaskState.COMPLETED && claimed.compareAndSet(false, true) && completion != null) {
                    completion.accept("");
                }
            });
        } catch (RejectedExecutionException rejected) {
            if (completion != null) completion.accept("");
        }
    }

    public void openVoiceLibraryFolderAsync() {
        execution.submit(taskSpec("open", 1), this::openVoiceLibraryFolder);
    }

    /** Keep recording independent of short inspections, imports and library scans. */
    public TtsVoiceRecorder.TaskExecutor audioTaskExecutor(boolean recording) {
        String operation = recording ? "record" : "inspect";
        int queueCapacity = recording ? 1 : 8;
        return (task, beforeStartFailure) -> {
            AtomicBoolean claimed = new AtomicBoolean();
            ProtocolTaskHandle handle;
            try {
                handle = submit(operation, queueCapacity, () -> {
                    if (claimed.compareAndSet(false, true)) task.run();
                });
            } catch (RejectedExecutionException rejected) {
                if (claimed.compareAndSet(false, true)) beforeStartFailure.accept(TtsVoiceRecorder.Result.Status.FAILED);
                return;
            }
            handle.settlement().whenComplete((state, failure) -> {
                if ((failure != null || state != ProtocolTaskState.COMPLETED)
                        && claimed.compareAndSet(false, true)) {
                    beforeStartFailure.accept(state == ProtocolTaskState.CANCELLED
                            ? TtsVoiceRecorder.Result.Status.CANCELLED : TtsVoiceRecorder.Result.Status.FAILED);
                }
            });
        };
    }

    private ProtocolTaskHandle submit(String operation, int queueCapacity, Runnable task) {
        // A cancelled handle may already have a running worker. Only the side that claimed
        // the work may complete it, particularly when an import just published its file.
        AtomicBoolean claimed = new AtomicBoolean();
        ProtocolTaskHandle handle = execution.submit(taskSpec(operation, queueCapacity), () -> {
            if (claimed.compareAndSet(false, true)) task.run();
        });
        if (handle.isDone() && claimed.compareAndSet(false, true)) {
            throw new RejectedExecutionException("Voice library IO unavailable");
        }
        return handle;
    }

    private ProtocolTaskSpec taskSpec(String operation, int queueCapacity) {
        return ProtocolTaskSpec.builder()
                .moduleId(TtsModuleId.VALUE)
                .lane(ExecutionLane.IO)
                .concurrencyKey(TtsModuleId.VALUE + ":voice-library:" + operation)
                .maxConcurrency(1)
                .queueCapacity(queueCapacity)
                .build();
    }

    private void openVoiceLibraryFolder() {
        try {
            Path dir = config.getVoiceLibraryPath();
            Files.createDirectories(dir);
            env.openFolder(dir);
        } catch (Exception e) {
            env.error("tts.voice_library.open_failed", e);
        }
    }

    private synchronized void refreshVoiceSamples() {
        if (!bundledSamplesInstalled) {
            try {
                BundledVoiceSamples.installMissing(config.getVoiceLibraryPath());
                bundledSamplesInstalled = true;
            } catch (IOException failure) {
                env.error("tts.voice_library.install_failed", failure);
            }
        }
        voiceSamples.set(scanVoiceSamples());
    }

    private List<String> scanVoiceSamples() {
        Path voiceDir = config.getVoiceLibraryPath();
        if (!Files.isDirectory(voiceDir)) {
            return Collections.emptyList();
        }
        try (var stream = Files.list(voiceDir)) {
            return stream
                    .filter(Files::isRegularFile)
                    .map(path -> path.getFileName().toString())
                    .filter(this::isSupportedAudioFile)
                    .sorted(String::compareToIgnoreCase)
                    .toList();
        } catch (IOException e) {
            return Collections.emptyList();
        }
    }

    private String importVoiceSample(Path source) {
        if (source == null || !Files.isRegularFile(source)) {
            return "";
        }
        String fileName = source.getFileName() == null ? "" : source.getFileName().toString();
        if (!isSupportedAudioFile(fileName)) {
            return "";
        }
        try {
            if (Files.size(source) > MAX_VOICE_SAMPLE_BYTES) {
                env.warn("tts.voice_library.import_too_large");
                return "";
            }
            Path dir = config.getVoiceLibraryPath();
            Files.createDirectories(dir);
            Path target = uniqueTarget(dir, fileName);
            if (target.getParent() == null || !target.startsWith(dir)) {
                // uniqueTarget already normalizes; this is the assertion that keeps a crafted file name
                // from turning the copy into a write somewhere else.
                return "";
            }
            Path staging = Files.createTempFile(dir, ".voice-import-", ".tmp");
            try {
                if (!copySample(source, staging)) {
                    env.warn("tts.voice_library.import_too_large");
                    return "";
                }
                // A same-directory move publishes complete audio and never replaces an existing sample.
                Files.move(staging, target);
                return target.getFileName().toString();
            } finally {
                Files.deleteIfExists(staging);
            }
        } catch (Exception e) {
            env.error("tts.voice_library.import_failed", e);
            return "";
        }
    }

    /** A recording still being written can grow after the initial size check. */
    private static boolean copySample(Path source, Path staging) throws IOException {
        try (InputStream input = Files.newInputStream(source); OutputStream output = Files.newOutputStream(staging)) {
            byte[] buffer = new byte[8192];
            long total = 0;
            for (int count; (count = input.read(buffer)) != -1; ) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
                total += count;
                if (total > MAX_VOICE_SAMPLE_BYTES) return false;
                output.write(buffer, 0, count);
            }
            return true;
        }
    }

    private Path uniqueTarget(Path dir, String fileName) {
        Path target = dir.resolve(fileName).normalize();
        if (!Files.exists(target)) {
            return target;
        }
        String base = fileName;
        String ext = "";
        int dot = fileName.lastIndexOf('.');
        if (dot > 0) {
            base = fileName.substring(0, dot);
            ext = fileName.substring(dot);
        }
        for (int i = 1; i < 1000; i++) {
            Path candidate = dir.resolve(base + "-" + i + ext).normalize();
            if (!Files.exists(candidate)) {
                return candidate;
            }
        }
        return dir.resolve(System.currentTimeMillis() + "-" + fileName).normalize();
    }

    private boolean isSupportedAudioFile(String name) {
        if (name == null) {
            return false;
        }
        String lower = name.toLowerCase(java.util.Locale.ROOT);
        return lower.endsWith(".wav") || lower.endsWith(".mp3") || lower.endsWith(".flac");
    }
}
