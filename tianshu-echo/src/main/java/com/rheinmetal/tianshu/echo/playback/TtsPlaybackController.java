package com.rheinmetal.tianshu.echo.playback;

import com.rheinmetal.tianshu.echo.TtsModuleId;

import com.rheinmetal.tianshu.api.IAudioBridge;
import com.rheinmetal.tianshu.api.IGameEnvironment;
import com.rheinmetal.tianshu.api.diagnostics.DiagnosticEvent;
import com.rheinmetal.tianshu.api.diagnostics.DiagnosticPrivacy;
import com.rheinmetal.tianshu.api.diagnostics.DiagnosticSeverity;
import com.rheinmetal.tianshu.echo.runtime.TtsRuntimeFailurePolicy;
import com.rheinmetal.tianshu.echo.runtime.TtsSession;
import com.rheinmetal.tianshu.echo.runtime.TtsSessionState;
import com.rheinmetal.tianshu.echo.runtime.TtsSynthesisScheduler;
import com.rheinmetal.tianshu.echo.runtime.TtsRequestSource;
import com.rheinmetal.tianshu.protocol.Priority;
import com.rheinmetal.tianshu.protocol.runtime.ExecutionLane;
import com.rheinmetal.tianshu.protocol.runtime.ModuleExecutionAccess;
import com.rheinmetal.tianshu.protocol.runtime.ProtocolTaskSpec;
import com.rheinmetal.tianshu.protocol.runtime.ProtocolTaskState;

import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.Map;
import java.time.Duration;

public final class TtsPlaybackController {
    private static final String MODULE_ID = TtsModuleId.VALUE;
    private static final String PLAYBACK_CONCURRENCY_KEY = MODULE_ID + ":playback";
    private static final Priority PLAYBACK_COMMAND_PRIORITY = Priority.NORMAL;

    private final IAudioBridge audioBridge;
    private final IGameEnvironment env;
    private final TtsPlaybackListener listener;
    private final ModuleExecutionAccess executorManager;
    private final Map<TtsSession, PlaybackSlot> slots = new LinkedHashMap<>();
    private long nextSequence;
    private PlaybackSlot activeSlot;
    private boolean bridgeTransitionPending;

    public TtsPlaybackController(IAudioBridge audioBridge, IGameEnvironment env, TtsPlaybackListener listener, ModuleExecutionAccess executorManager) {
        this.audioBridge = audioBridge;
        this.env = env;
        this.listener = listener;
        this.executorManager = executorManager;
    }

    public synchronized boolean enqueue(TtsSession session) {
        if (session == null || session.isTerminal()) {
            return false;
        }
        slots.computeIfAbsent(session, ignored -> new PlaybackSlot(session, TtsSynthesisScheduler.priorityFor(session.request()), nextSequence++));
        activateNextIfPossible();
        return true;
    }

    public synchronized void removeQueued(TtsSession session) {
        if (session == null) {
            return;
        }
        PlaybackSlot slot = slots.get(session);
        if (slot == null || slot == activeSlot) {
            return;
        }
        slot.cancelled = true;
        slot.audio.clear();
        slot.cancelPreviewQueue();
        slots.remove(session);
        activateNextIfPossible();
    }

    public synchronized void begin(TtsSession session, int sampleRate) {
        PlaybackSlot slot = slots.get(session);
        if (slot == null || session.isTerminal()) {
            return;
        }
        slot.sampleRate = sampleRate;
        slot.previewQueue = TtsRequestSource.PREVIEW.equals(session.request().source())
                ? new TtsPreviewAudioQueue(TtsPreviewPlaybackPolicy.defaults(sampleRate))
                : null;
        slot.ready = true;
        session.transition(TtsSessionState.PLAYING);
        activateNextIfPossible();
    }

    public boolean feed(TtsSession session, byte[] audio) {
        PlaybackSlot slot;
        synchronized (this) {
            slot = slots.get(session);
            if (audio == null || audio.length == 0 || slot == null || slot.cancelled || slot.finishRequested || session.isTerminal()) {
                return false;
            }
            if (slot.previewQueue == null) {
                slot.audio.addLast(audio);
                if (slot == activeSlot) {
                    schedulePump(slot);
                }
                return true;
            }
        }
        return feedPreview(slot, audio);
    }

    private boolean feedPreview(PlaybackSlot slot, byte[] audio) {
        int offset = 0;
        while (offset < audio.length) {
            long started = System.nanoTime();
            int accepted = slot.previewQueue.offer(audio, offset, Duration.ofSeconds(30), slot.session::isTerminal);
            synchronized (this) {
                if (slot.cancelled || slot.finishRequested || slot.session.isTerminal()) {
                    return false;
                }
                if (accepted == 0) {
                    failPlayback(slot);
                    return false;
                }
                offset += accepted;
                if (slot.firstChunkAtMillis == 0L) {
                    slot.firstChunkAtMillis = System.currentTimeMillis();
                }
                slot.chunkCount++;
                slot.generatedPcmBytes += accepted;
                slot.backpressureMillis += (System.nanoTime() - started) / 1_000_000L;
                slot.lowestQueueMillis = Math.min(slot.lowestQueueMillis, slot.previewQueue.bufferedMillis());
                if (slot == activeSlot) {
                    schedulePump(slot);
                }
            }
        }
        return true;
    }

    public synchronized void finish(TtsSession session) {
        PlaybackSlot slot = slots.get(session);
        if (slot == null || slot.cancelled || session.isTerminal()) {
            return;
        }
        slot.finishRequested = true;
        if (slot.previewQueue != null) {
            if (slot.chunkCount == 0) {
                failPlayback(slot);
                return;
            }
            slot.previewQueue.finish();
        }
        session.transition(TtsSessionState.DRAINING);
        if (slot == activeSlot) {
            schedulePump(slot);
        }
    }

    public synchronized void stopActive(String reason) {
        if (activeSlot == null) {
            return;
        }
        cancelSlot(activeSlot, reason);
    }

    public synchronized void cancel(TtsSession session, String reason) {
        if (session == null) {
            return;
        }
        PlaybackSlot slot = slots.get(session);
        session.cancel(reason);
        if (slot == null) {
            return;
        }
        cancelSlot(slot, reason);
    }

    public synchronized void stopAll(String reason) {
        for (PlaybackSlot slot : slots.values()) {
            slot.session.cancel(reason);
            slot.cancelled = true;
            slot.audio.clear();
            slot.cancelPreviewQueue();
        }
        slots.clear();
        activeSlot = null;
        bridgeTransitionPending = true;
        submitStopCommand();
    }

    public synchronized boolean isBusy() {
        return !slots.isEmpty();
    }

    public synchronized TtsSession activeSession() {
        return activeSlot == null ? null : activeSlot.session;
    }

    public synchronized void clearIfActive(TtsSession session) {
        PlaybackSlot slot = slots.remove(session);
        if (slot == null || activeSlot != slot) {
            return;
        }
        slot.audio.clear();
        activeSlot = null;
        activateNextIfPossible();
    }

    /**
     * Releases a slot whose audio has been fully handed to the audio device.
     * <p>
     * Session level bookkeeping stays with {@link TtsPlaybackListener}, which the audio bridge
     * notifies. This method only guarantees that the controller never keeps an active slot whose
     * FINISH has already been issued, so a missing or late completion hook can never wedge
     * playback into permanent silence.
     */
    private void releaseFinishedSlot(PlaybackSlot slot) {
        slots.remove(slot.session);
        if (activeSlot == slot) {
            activeSlot = null;
            activateNextIfPossible();
        }
    }

    private void cancelSlot(PlaybackSlot slot, String reason) {
        slot.session.cancel(reason);
        slot.cancelled = true;
        slot.audio.clear();
        slot.cancelPreviewQueue();
        slots.remove(slot.session);
        if (activeSlot != slot) {
            activateNextIfPossible();
            return;
        }
        activeSlot = null;
        bridgeTransitionPending = true;
        submitStopCommand();
    }

    private void activateNextIfPossible() {
        if (activeSlot != null || bridgeTransitionPending) {
            return;
        }
        slots.entrySet().removeIf(entry -> entry.getValue().cancelled || entry.getKey().isTerminal());
        PlaybackSlot next = null;
        for (PlaybackSlot candidate : slots.values()) {
            if (next == null
                    || candidate.admissionPriority.weight() > next.admissionPriority.weight()
                    || (candidate.admissionPriority == next.admissionPriority && candidate.sequence < next.sequence)) {
                next = candidate;
            }
        }
        if (next == null || !next.ready) {
            return;
        }
        activeSlot = next;
        schedulePump(next);
    }

    private void schedulePump(PlaybackSlot slot) {
        if (slot.pumpScheduled || slot.cancelled || activeSlot != slot) {
            return;
        }
        slot.pumpScheduled = true;
        ProtocolTaskState state = executorManager.submit(playbackTaskSpec(slot.session, "pump"), () -> pump(slot)).state();
        if (state == ProtocolTaskState.REJECTED) {
            env.warn("TTS playback task was rejected");
            failPlayback(slot);
        }
    }

    private void pump(PlaybackSlot slot) {
        while (true) {
            PlaybackCommand command;
            synchronized (this) {
                if (activeSlot != slot || slot.cancelled || slot.session.isTerminal()) {
                    slot.pumpScheduled = false;
                    return;
                }
                if (!slot.startIssued) {
                    if (slot.previewQueue != null && (slot.chunkCount == 0 || !slot.previewQueue.canStart())) {
                        slot.pumpScheduled = false;
                        return;
                    }
                    slot.startIssued = true;
                    command = PlaybackCommand.start(slot.sampleRate);
                } else if (slot.previewQueue != null) {
                    TtsPreviewAudioQueue.Poll polled = slot.previewQueue.poll();
                    if (polled.result() == TtsPreviewAudioQueue.PollResult.AUDIO) {
                        command = PlaybackCommand.feed(polled.audio());
                    } else if (slot.finishRequested && !slot.finishIssued) {
                        slot.finishIssued = true;
                        command = PlaybackCommand.finish();
                    } else {
                        slot.underrunCount++;
                        publishPreviewUnderrun(slot);
                        slot.pumpScheduled = false;
                        return;
                    }
                } else if (!slot.audio.isEmpty()) {
                    command = PlaybackCommand.feed(slot.audio.removeFirst());
                } else if (slot.finishRequested && !slot.finishIssued) {
                    slot.finishIssued = true;
                    command = PlaybackCommand.finish();
                } else {
                    slot.pumpScheduled = false;
                    return;
                }
            }
            try {
                execute(slot, command);
            } catch (Throwable throwable) {
                TtsRuntimeFailurePolicy.rethrowFatal(throwable);
                env.error("TTS playback command failed", throwable);
                synchronized (this) {
                    if (slot == activeSlot) {
                        failPlayback(slot);
                    }
                }
                return;
            }
            if (command.type == PlaybackCommandType.FINISH) {
                synchronized (this) {
                    slot.pumpScheduled = false;
                    publishPreviewMetrics(slot);
                    releaseFinishedSlot(slot);
                }
                return;
            }
        }
    }

    private void failPlayback(PlaybackSlot slot) {
        slot.cancelled = true;
        slot.pumpScheduled = false;
        slot.audio.clear();
        slot.cancelPreviewQueue();
        slots.remove(slot.session);
        boolean active = activeSlot == slot;
        if (active) {
            activeSlot = null;
            bridgeTransitionPending = true;
        }
        try {
            listener.onPlaybackFinished(slot.session, IAudioBridge.PlaybackOutcome.FAILED);
        } finally {
            if (active) {
                submitStopCommand();
            } else {
                activateNextIfPossible();
            }
        }
    }

    private void execute(PlaybackSlot slot, PlaybackCommand command) {
        switch (command.type) {
            case START -> {
                // A device that could not open, write or drain is a failure of this sentence, not a finished one:
                // the listener decides what a failed sentence means for the session, and the queue still advances.
                audioBridge.setOnPlaybackFinished(outcome -> listener.onPlaybackFinished(slot.session, outcome));
                audioBridge.startTtsPlayback(slot.session.request().requestId(), command.sampleRate);
                synchronized (this) {
                    slot.startedAtMillis = System.currentTimeMillis();
                }
                publishPreviewStart(slot);
            }
            case FEED -> audioBridge.feedTtsAudio(slot.session.request().requestId(), command.audio);
            case FINISH -> audioBridge.finishTtsPlayback(slot.session.request().requestId());
        }
    }

    /**
     * Records the buffer the preview actually started with. A start buffer close to one chunk means the
     * next chunk has to arrive before the first one is consumed; that is the window where an opening
     * stutter shows up.
     */
    private void publishPreviewStart(PlaybackSlot slot) {
        if (slot == null || slot.previewQueue == null) {
            return;
        }
        long bufferedMillis = slot.previewQueue.bufferedMillis();
        env.diagnostics().publish(DiagnosticEvent.now(
                MODULE_ID,
                "TTS_PREVIEW_PLAYBACK_START",
                DiagnosticSeverity.DEBUG,
                DiagnosticPrivacy.REDACTED,
                Map.of(
                        "requestId", slot.session.request().requestId(),
                        "sampleRate", Integer.toString(slot.sampleRate),
                        "startBufferMillis", Long.toString(bufferedMillis),
                        "firstChunkLatencyMillis", Long.toString(Math.max(0L,
                                slot.firstChunkAtMillis - slot.session.createdAtMillis())),
                        "playbackStartWaitMillis", Long.toString(Math.max(0L,
                                slot.startedAtMillis - slot.firstChunkAtMillis))
                )
        ));
    }

    /** One entry per real underrun, so an opening gap can be told apart from a steady-state one. */
    private void publishPreviewUnderrun(PlaybackSlot slot) {
        if (slot == null || slot.previewQueue == null) {
            return;
        }
        env.diagnostics().publish(DiagnosticEvent.now(
                MODULE_ID,
                "TTS_PREVIEW_UNDERRUN",
                DiagnosticSeverity.WARN,
                DiagnosticPrivacy.REDACTED,
                Map.of(
                        "requestId", slot.session.request().requestId(),
                        "chunkCount", Integer.toString(slot.chunkCount),
                        "generatedPcmMillis", Long.toString(slot.previewQueue.audioDurationMillis(slot.generatedPcmBytes)),
                        "bufferedMillis", Long.toString(slot.previewQueue.bufferedMillis()),
                        "underrunCount", Integer.toString(slot.underrunCount),
                        "finishRequested", Boolean.toString(slot.finishRequested)
                )
        ));
    }

    private void publishPreviewMetrics(PlaybackSlot slot) {
        if (slot == null || slot.previewQueue == null || slot.metricsPublished || slot.chunkCount == 0) {
            return;
        }
        slot.metricsPublished = true;
        TtsPlaybackMetrics metrics = new TtsPlaybackMetrics(
                slot.session.request().requestId(),
                slot.firstChunkAtMillis,
                slot.startedAtMillis,
                slot.chunkCount,
                slot.previewQueue.audioDurationMillis(slot.generatedPcmBytes),
                slot.lowestQueueMillis == Long.MAX_VALUE ? 0L : slot.lowestQueueMillis,
                slot.backpressureMillis,
                slot.underrunCount
        );
        env.diagnostics().publish(DiagnosticEvent.now(
                MODULE_ID,
                "TTS_PREVIEW_PLAYBACK_METRICS",
                DiagnosticSeverity.DEBUG,
                DiagnosticPrivacy.REDACTED,
                Map.of(
                        "requestId", metrics.requestId(),
                        "chunkCount", Integer.toString(metrics.chunkCount()),
                        "generatedPcmMillis", Long.toString(metrics.generatedPcmMillis()),
                        "lowestQueueMillis", Long.toString(metrics.lowestQueueMillis()),
                        "backpressureMillis", Long.toString(metrics.backpressureMillis()),
                        "queueEmptyCount", Integer.toString(metrics.underrunCount()),
                        "firstChunkLatencyMillis", Long.toString(Math.max(0L,
                                metrics.firstChunkAtMillis() - slot.session.createdAtMillis())),
                        "playbackStartWaitMillis", Long.toString(Math.max(0L,
                                metrics.startedAtMillis() - metrics.firstChunkAtMillis()))
                )
        ));
    }

    private void submitStopCommand() {
        ProtocolTaskState state = executorManager.submit(playbackTaskSpec(null, "stop"), () -> {
            try {
                audioBridge.stopTtsPlayback();
            } catch (Throwable throwable) {
                TtsRuntimeFailurePolicy.rethrowFatal(throwable);
                env.error("TTS playback stop failed", throwable);
            } finally {
                synchronized (TtsPlaybackController.this) {
                    bridgeTransitionPending = false;
                    activateNextIfPossible();
                }
            }
        }).state();
        if (state == ProtocolTaskState.REJECTED) {
            bridgeTransitionPending = false;
            env.warn("TTS playback stop task was rejected");
            activateNextIfPossible();
        }
    }

    private ProtocolTaskSpec playbackTaskSpec(TtsSession session, String action) {
        return ProtocolTaskSpec.builder()
                .taskId("tts-playback:" + action + ":" + System.nanoTime())
                .moduleId(MODULE_ID)
                .lane(ExecutionLane.AUDIO_IO)
                .envelopeId(session == null ? "" : session.request().envelopeId())
                .priority(PLAYBACK_COMMAND_PRIORITY)
                .concurrencyKey(PLAYBACK_CONCURRENCY_KEY)
                .maxConcurrency(1)
                .queueCapacity(256)
                .build();
    }

    private static final class PlaybackSlot {
        private final TtsSession session;
        private final Priority admissionPriority;
        private final long sequence;
        private final ArrayDeque<byte[]> audio = new ArrayDeque<>();
        private int sampleRate;
        private boolean ready;
        private boolean startIssued;
        private boolean finishRequested;
        private boolean finishIssued;
        private boolean pumpScheduled;
        private boolean cancelled;
        private TtsPreviewAudioQueue previewQueue;
        private long firstChunkAtMillis;
        private long startedAtMillis;
        private int chunkCount;
        private long generatedPcmBytes;
        private long lowestQueueMillis = Long.MAX_VALUE;
        private long backpressureMillis;
        private int underrunCount;
        private boolean metricsPublished;

        private PlaybackSlot(TtsSession session, Priority admissionPriority, long sequence) {
            this.session = session;
            this.admissionPriority = admissionPriority;
            this.sequence = sequence;
        }

        private void cancelPreviewQueue() {
            if (previewQueue != null) {
                previewQueue.cancel();
            }
        }
    }

    private enum PlaybackCommandType {
        START,
        FEED,
        FINISH
    }

    private static final class PlaybackCommand {
        private final PlaybackCommandType type;
        private final int sampleRate;
        private final byte[] audio;

        private PlaybackCommand(PlaybackCommandType type, int sampleRate, byte[] audio) {
            this.type = type;
            this.sampleRate = sampleRate;
            this.audio = audio;
        }

        private static PlaybackCommand start(int sampleRate) {
            return new PlaybackCommand(PlaybackCommandType.START, sampleRate, null);
        }

        private static PlaybackCommand feed(byte[] audio) {
            return new PlaybackCommand(PlaybackCommandType.FEED, 0, audio);
        }

        private static PlaybackCommand finish() {
            return new PlaybackCommand(PlaybackCommandType.FINISH, 0, null);
        }
    }
}
