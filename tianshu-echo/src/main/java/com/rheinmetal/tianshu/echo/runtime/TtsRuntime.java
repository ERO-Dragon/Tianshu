package com.rheinmetal.tianshu.echo.runtime;

import com.rheinmetal.tianshu.api.IAudioBridge;
import com.rheinmetal.tianshu.api.IGameEnvironment;
import com.rheinmetal.tianshu.api.diagnostics.DiagnosticEvent;
import com.rheinmetal.tianshu.api.diagnostics.DiagnosticPrivacy;
import com.rheinmetal.tianshu.api.diagnostics.DiagnosticSeverity;
import com.rheinmetal.tianshu.echo.playback.TtsPlaybackController;
import com.rheinmetal.tianshu.echo.playback.TtsPlaybackListener;
import com.rheinmetal.tianshu.echo.synthesis.LocalTtsBackendSelection;
import com.rheinmetal.tianshu.echo.synthesis.TtsAudioDelivery;
import com.rheinmetal.tianshu.echo.synthesis.TtsAudioSink;
import com.rheinmetal.tianshu.echo.synthesis.TtsPlaybackBufferEstimate;
import com.rheinmetal.tianshu.echo.synthesis.TtsBackendSelection;
import com.rheinmetal.tianshu.echo.synthesis.TtsSynthesisEngine;
import com.rheinmetal.tianshu.echo.synthesis.TtsSynthesisMetrics;
import com.rheinmetal.tianshu.echo.synthesis.TtsSynthesisMode;
import com.rheinmetal.tianshu.echo.TtsModuleId;
import com.rheinmetal.tianshu.echo.text.TtsTextNormalizer;
import com.rheinmetal.tianshu.model.NativeModelLoadQueue;
import com.rheinmetal.tianshu.protocol.Priority;
import com.rheinmetal.tianshu.echo.contract.TtsPlaybackPlacement;
import com.rheinmetal.tianshu.echo.contract.TtsAudioAckPayload;
import com.rheinmetal.tianshu.echo.contract.TtsPlaybackState;
import com.rheinmetal.tianshu.echo.contract.TtsRequestStatus;
import com.rheinmetal.tianshu.echo.contract.TtsRequestStatusPayload;
import com.rheinmetal.tianshu.echo.contract.TtsTextInputMode;
import com.rheinmetal.tianshu.protocol.runtime.ModuleExecutionAccess;
import com.rheinmetal.tianshu.protocol.runtime.ProtocolTaskHandle;
import com.rheinmetal.tianshu.protocol.runtime.ProtocolTaskState;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public final class TtsRuntime implements TtsPlaybackListener {
    private static final int MAX_PREPARED_SPEECH_GROUPS = 2;
    /**
     * Upper bound for the cancelled-stream barrier. A stream whose end packet never arrives would
     * otherwise keep its key here for the lifetime of the session, so the oldest one is evicted.
     */
    private static final int MAX_DROPPED_STREAMS = 256;
    /**
     * How long a stream may stay silent before the next request reclaims its slot. The contract says TTS
     * never guesses that a session ended, so a caller that stops sending keeps its slot; this is the
     * escape hatch for a caller that died mid-stream.
     */
    private static final long STREAM_IDLE_TIMEOUT_MILLIS = 20_000L;
    private final IGameEnvironment env;
    private final ModuleExecutionAccess executorManager;
    private final TtsSynthesisEngine synthesisEngine;
    private final TtsSynthesisScheduler synthesisScheduler;
    private final TtsSynthesisTaskCoordinator synthesisTaskCoordinator;
    private final TtsModelLifecycleCoordinator modelLifecycleCoordinator;
    private final Object speechInputLock = new Object();
    private final TtsPlaybackController playbackController;
    private final TtsSessionManager sessionManager = new TtsSessionManager();
    private final TtsSpeechInputAssembler speechInputAssembler = new TtsSpeechInputAssembler();
    private final TtsSpeechSessionCoordinator speechSessionCoordinator = new TtsSpeechSessionCoordinator();
    private final Map<TtsSpeechSessionRef, SpeechContext> speechContexts = new ConcurrentHashMap<>();
    private final Map<TtsSession, TtsSpeechSessionCoordinator.SentenceWork> sentenceWorks = new ConcurrentHashMap<>();
    private final Map<TtsSpeechSessionCoordinator.SentenceWork, TtsSession> workSessions = new ConcurrentHashMap<>();
    private final Map<TtsSpeechSessionCoordinator.SentenceWork, PreparedSpeech> preparedSpeech = new ConcurrentHashMap<>();
    private final Set<TtsSpeechSessionCoordinator.SentenceWork> preparingSpeech = ConcurrentHashMap.newKeySet();
    private final Map<TtsSpeechSessionKey, TtsSpeechSessionRef> droppedStreams = new LinkedHashMap<>();
    private final TtsTextNormalizer normalizer = new TtsTextNormalizer();
    private final TtsPlaybackBufferTracker playbackBufferTracker = new TtsPlaybackBufferTracker();
    private final TtsAdaptiveSynthesisPolicy synthesisPolicy;
    private final Consumer<TtsSession> sessionStatusPublisher;
    private final Consumer<TtsPlaybackState> playbackStatePublisher;
    private final Consumer<TtsRequestStatusPayload> requestStatusPublisher;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicReference<TtsFailure> lastFailure = new AtomicReference<>();
    private final AtomicReference<TtsPlaybackState> lastPublishedState = new AtomicReference<>();

    public TtsRuntime(IGameEnvironment env, ModuleExecutionAccess executorManager, TtsSynthesisEngine synthesisEngine, IAudioBridge audioBridge, Consumer<TtsSession> sessionStatusPublisher, Consumer<TtsPlaybackState> playbackStatePublisher) {
        this(env, executorManager, synthesisEngine, audioBridge, sessionStatusPublisher, playbackStatePublisher, ignored -> { });
    }

    public TtsRuntime(
            IGameEnvironment env,
            ModuleExecutionAccess executorManager,
            TtsSynthesisEngine synthesisEngine,
            IAudioBridge audioBridge,
            Consumer<TtsSession> sessionStatusPublisher,
            Consumer<TtsPlaybackState> playbackStatePublisher,
            Consumer<TtsRequestStatusPayload> requestStatusPublisher
    ) {
        this(env, executorManager, synthesisEngine, audioBridge, sessionStatusPublisher, playbackStatePublisher, requestStatusPublisher, ignored -> { }, null, ignored -> { });
    }

    public TtsRuntime(
            IGameEnvironment env,
            ModuleExecutionAccess executorManager,
            TtsSynthesisEngine synthesisEngine,
            IAudioBridge audioBridge,
            Consumer<TtsSession> sessionStatusPublisher,
            Consumer<TtsPlaybackState> playbackStatePublisher,
            Consumer<TtsRequestStatusPayload> requestStatusPublisher,
            Consumer<Boolean> modelLoadingPublisher
    ) {
        this(env, executorManager, synthesisEngine, audioBridge, sessionStatusPublisher,
                playbackStatePublisher, requestStatusPublisher, modelLoadingPublisher,
                null, ignored -> { });
    }

    /**
     * @param loadQueue     the process-wide serial gate every native model load goes through; the speech
     *                      model is a deferred request there, because retrieval is the dialogue precondition
     * @param availability  told when outside synthesis becomes possible or impossible, which is what the
     *                      module's capability bits have to follow
     */
    public TtsRuntime(
            IGameEnvironment env,
            ModuleExecutionAccess executorManager,
            TtsSynthesisEngine synthesisEngine,
            IAudioBridge audioBridge,
            Consumer<TtsSession> sessionStatusPublisher,
            Consumer<TtsPlaybackState> playbackStatePublisher,
            Consumer<TtsRequestStatusPayload> requestStatusPublisher,
            Consumer<Boolean> modelLoadingPublisher,
            NativeModelLoadQueue loadQueue,
            Consumer<Boolean> availability
    ) {
        this.env = env;
        this.executorManager = executorManager;
        this.synthesisEngine = synthesisEngine;
        this.synthesisScheduler = new TtsSynthesisScheduler(executorManager, synthesisEngine);
        this.synthesisPolicy = new TtsAdaptiveSynthesisPolicy();
        this.synthesisTaskCoordinator = new TtsSynthesisTaskCoordinator(synthesisEngine, synthesisScheduler, synthesisPolicy, lastFailure::set);
        this.modelLifecycleCoordinator = new TtsModelLifecycleCoordinator(executorManager, synthesisEngine, lastFailure::set, modelLoadingPublisher, loadQueue);
        this.modelLifecycleCoordinator.observeAvailability(availability);
        this.playbackController = new TtsPlaybackController(audioBridge, env, this, executorManager);
        this.sessionStatusPublisher = sessionStatusPublisher == null ? ignored -> {} : sessionStatusPublisher;
        this.playbackStatePublisher = playbackStatePublisher == null ? ignored -> {} : playbackStatePublisher;
        this.requestStatusPublisher = requestStatusPublisher == null ? ignored -> { } : requestStatusPublisher;
    }

    public TtsRuntime(
            IGameEnvironment env,
            ModuleExecutionAccess executorManager,
            TtsSynthesisEngine synthesisEngine,
            IAudioBridge audioBridge,
            Consumer<TtsSession> sessionStatusPublisher,
            Consumer<TtsPlaybackState> playbackStatePublisher,
            Consumer<TtsRequestStatusPayload> requestStatusPublisher,
            Consumer<Boolean> modelLoadingPublisher,
            NativeModelLoadQueue loadQueue
    ) {
        this(env, executorManager, synthesisEngine, audioBridge, sessionStatusPublisher, playbackStatePublisher,
                requestStatusPublisher, modelLoadingPublisher, loadQueue, ignored -> { });
    }

    public TtsOperationResult prepare(Consumer<Boolean> completion) {
        return prepare(TtsVoiceProfile.defaults(), completion);
    }

    public TtsOperationResult prepare(TtsVoiceProfile voiceProfile, Consumer<Boolean> completion) {
        synchronized (speechInputLock) {
            running.set(true);
        }
        publishPlaybackState();
        return modelLifecycleCoordinator.prepare(voiceProfile, initialized -> {
            publishPlaybackState();
            if (completion != null) {
                completion.accept(initialized);
            }
        });
    }

    public void start() {
        synchronized (speechInputLock) {
            running.set(true);
        }
        publishPlaybackState();
    }

    public void stop() {
        List<TtsSession> cancelled;
        synchronized (speechInputLock) {
            running.set(false);
            modelLifecycleCoordinator.cancelPreparingPreview();
            speechInputAssembler.clear();
            speechSessionCoordinator.clear();
            publishSpeechTerminations();
            speechContexts.clear();
            sentenceWorks.clear();
            workSessions.clear();
            preparedSpeech.clear();
            preparingSpeech.clear();
            clearDroppedStreams();
            cancelled = sessionManager.cancelAll("runtime stopped");
        }
        synthesisTaskCoordinator.cancelAll("runtime stopped");
        cancelled.forEach(sessionStatusPublisher);
        synthesisEngine.interrupt();
        playbackController.stopAll("runtime stopped");
        playbackBufferTracker.clear();
        publishPlaybackState();
    }

    /**
     * How long {@link #destroy()} waits for the queued engine close. The close is ordered behind any running
     * inference, so this is a bound on "give it a moment", not a correctness requirement: a task that is
     * still queued runs as soon as the lane reaches it.
     */
    private static final long ENGINE_CLOSE_WAIT_MILLIS = 3_000L;

    public void destroy() {
        stop();
        sessionManager.clear();
        ProtocolTaskHandle closeTask = modelLifecycleCoordinator.shutdown();
        if (closeTask == null) {
            // The model lane refused the close, so nothing else can ever reach the engine; this frame is its
            // last owner. Leaving it open would hold a whole model's native memory for the rest of the run.
            shutdownEngineInline();
            return;
        }
        if (!awaitEngineClosed(closeTask)) {
            // A long inference is still in front of the close. The task keeps its place in the lane and runs
            // as soon as that inference returns — waiting longer here would only stall leaving the world.
            env.warn("TTS model close is still queued behind running work");
        }
    }

    private boolean awaitEngineClosed(ProtocolTaskHandle closeTask) {
        long deadline = System.currentTimeMillis() + ENGINE_CLOSE_WAIT_MILLIS;
        while (System.currentTimeMillis() < deadline) {
            if (closeTask.isDone()) {
                return true;
            }
            try {
                Thread.sleep(10L);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return closeTask.isDone();
            }
        }
        return closeTask.isDone();
    }

    private void shutdownEngineInline() {
        try {
            synthesisEngine.shutdown();
        } catch (RuntimeException ignored) {
            // A dead engine has nothing left to report.
        }
    }

    public boolean isReady() {
        return running.get() && synthesisEngine.isInitialized();
    }

    public int sampleRate() {
        return synthesisEngine.sampleRate();
    }

    public TtsRuntimeSnapshot snapshot() {
        Optional<TtsSession> active = sessionManager.active();
        TtsSession session = active.orElse(null);
        TtsFailure failure = session != null && session.failure() != null ? session.failure() : lastFailure.get();
        TtsRequest request = session == null ? null : session.request();
        return new TtsRuntimeSnapshot(
                true,
                running.get(),
                isReady(),
                synthesisEngine.isInitialized(),
                synthesisEngine.isAutoregressive(),
                synthesisEngine.activeModelName(),
                stateOf(session),
                request == null ? "" : request.requestId(),
                request == null ? "" : request.source().value(),
                request == null ? Priority.NORMAL : request.priority(),
                failure == null ? TtsFailureCode.UNKNOWN : failure.code(),
                failure == null ? "" : failure.message(),
                System.currentTimeMillis()
        );
    }

    public TtsOperationResult submit(TtsRequest request, Runnable onComplete, Consumer<TtsFailure> onFailure) {
        if (request == null) {
            return reject(TtsFailureCode.INVALID_REQUEST, "TTS request is invalid", onFailure);
        }
        TtsSpeechSessionKey key = TtsSpeechSessionKey.of(
                request.source().value(),
                0L,
                0,
                request.requestId()
        );
        return submitSpeech(key, TtsTextInputMode.DOCUMENT, true, request, onComplete, onFailure);
    }

    public TtsOperationResult submitSpeech(
            TtsSpeechSessionKey key,
            TtsTextInputMode inputMode,
            boolean end,
            TtsRequest request
    ) {
        return submitSpeech(key, inputMode, end, request, null, null);
    }

    private TtsOperationResult submitSpeech(
            TtsSpeechSessionKey key,
            TtsTextInputMode inputMode,
            boolean end,
            TtsRequest request,
            Runnable onComplete,
            Consumer<TtsFailure> onFailure
    ) {
        synchronized (speechInputLock) {
            return submitSpeechLocked(key, inputMode, end, request, onComplete, onFailure);
        }
    }

    private TtsOperationResult submitSpeechLocked(
            TtsSpeechSessionKey key,
            TtsTextInputMode inputMode,
            boolean end,
            TtsRequest request,
            Runnable onComplete,
            Consumer<TtsFailure> onFailure
    ) {
        if (!running.get()) {
            return reject(TtsFailureCode.RUNTIME_NOT_RUNNING, "TTS runtime is not running", onFailure);
        }
        if (key == null || request == null || request.text() == null) {
            return reject(TtsFailureCode.INVALID_REQUEST, "TTS speech request is invalid", onFailure);
        }
        if (!modelLifecycleCoordinator.allowsSynthesis(request)) {
            return reject(TtsFailureCode.SYNTHESIS_ENGINE_UNAVAILABLE, "TTS model lifecycle is busy", onFailure);
        }
        if (!isStreamDropped(key)) {
            // Only reclaim while accepting work: a stream is a caller's open statement, and the sweep is
            // the only place that guesses, so it runs where a new request would otherwise be blocked.
            reapIdleStreams(System.currentTimeMillis());
        }
        if (isStreamDropped(key)) {
            if (end) {
                clearDroppedStream(droppedStreams.get(key));
            }
            return TtsOperationResult.accepted(request.requestId());
        }

        TtsSpeechInputAssembler.Batch batch;
        try {
            batch = speechInputAssembler.accept(key, inputMode, request.text(), end);
        } catch (IllegalArgumentException exception) {
            return reject(TtsFailureCode.INVALID_REQUEST, exception.getMessage(), onFailure);
        }
        List<String> sentences = new ArrayList<>(batch.sentences().size());
        Map<TtsTextNormalizer.Script, Integer> removed = new EnumMap<>(TtsTextNormalizer.Script.class);
        for (String sentence : batch.sentences()) {
            TtsTextNormalizer.Result normalized = normalizeSpeechResult(sentence);
            mergeRemoved(removed, normalized);
            if (!normalized.text().isBlank()) {
                sentences.add(normalized.text());
            }
        }
        if (inputMode != TtsTextInputMode.DOCUMENT) {
            // A stream is many packets; the count and "did it say anything at all" belong to the stream.
            speechInputAssembler.noteScriptLoss(batch.ref(), removed, !sentences.isEmpty());
        }
        if (inputMode == TtsTextInputMode.DOCUMENT) {
            if (sentences.isEmpty()) {
                speechInputAssembler.cancel(batch.ref());
                TtsFailure failure = unspeakable(removed,
                        "TTS_SPEECH_TEXT_EMPTY", "TTS_SPEECH_TEXT_SCRIPT_UNSUPPORTED");
                return reject(failure.code(), failure.message(), onFailure);
            }
        } else if (end && batch.opened() && sentences.isEmpty()) {
            // An end packet that both opened and closed a stream with nothing this model can say. The
            // stream is already finished, so the bookkeeping closes with it.
            finishSpeechStream(batch.ref());
            return TtsOperationResult.accepted(request.requestId());
        }

        if (batch.opened()) {
            TtsSpeechSessionCoordinator.Admission admission = speechSessionCoordinator.admit(
                    batch.ref(),
                    placementOf(request.playbackPolicy()),
                    request.priority()
            );
            if (admission.state() == TtsSpeechSessionCoordinator.AdmissionState.REJECTED) {
                speechInputAssembler.cancel(batch.ref());
                if (inputMode != TtsTextInputMode.DOCUMENT) {
                    // A stream whose first packet never got a slot must not continue with a headless sentence.
                    markStreamDropped(batch.ref());
                }
                return reject(TtsFailureCode.QUEUE_FULL, "TTS speech session queue is full", onFailure);
            }
            if (admission.state() == TtsSpeechSessionCoordinator.AdmissionState.DROPPED) {
                markStreamDropped(batch.ref());
                speechInputAssembler.cancel(batch.ref());
                publishStandaloneRequestStatus(
                        key,
                        request,
                        TtsRequestStatus.CANCELLED,
                        TtsFailureCode.CANCELLED.name()
                );
                if (batch.ended()) {
                    clearDroppedStream(batch.ref());
                }
                return TtsOperationResult.accepted(request.requestId());
            }
            if (admission.state() == TtsSpeechSessionCoordinator.AdmissionState.ACCEPTED) {
                speechContexts.put(batch.ref(), new SpeechContext(request, onComplete, onFailure));
                if (TtsRequestSource.PREVIEW.equals(request.source())
                        && !modelLifecycleCoordinator.admitPreview(request.requestId())) {
                    cancelSpeechSession(batch.ref(), "preview cancelled");
                    return TtsOperationResult.accepted(request.requestId());
                }
                publishRequestStatus(batch.ref(), request, TtsRequestStatus.QUEUED, "");
            }
            cancelSentenceWork(admission.cancelledWork(), "interrupted by " + request.requestId());
        }

        for (String sentence : sentences) {
            speechSessionCoordinator.appendSentence(batch.ref(), sentence);
        }
        if (batch.ended()) {
            speechSessionCoordinator.end(batch.ref());
            finishSpeechStream(batch.ref());
        }
        publishSpeechTerminations();
        scheduleNextSpeechSentence();
        scheduleSpeechPreparation();
        return TtsOperationResult.accepted(request.requestId());
    }

    public TtsOperationResult synthesize(
            TtsRequest request,
            long ttlMillis,
            Consumer<byte[]> onAudio,
            Runnable onStarted,
            Runnable onComplete,
            Consumer<TtsFailure> onFailure
    ) {
        if (!running.get()) {
            TtsFailure failure = TtsFailure.of(TtsFailureCode.RUNTIME_NOT_RUNNING, "TTS_RUNTIME_NOT_RUNNING");
            lastFailure.set(failure);
            fail(onFailure, failure);
            return TtsOperationResult.rejected(failure);
        }
        if (request == null || request.text() == null) {
            TtsFailure failure = TtsFailure.of(TtsFailureCode.INVALID_REQUEST, "TTS_SYNTHESIS_REQUEST_INVALID");
            lastFailure.set(failure);
            fail(onFailure, failure);
            return TtsOperationResult.rejected(failure);
        }
        if (!modelLifecycleCoordinator.allowsSynthesis(request)) {
            TtsFailure failure = TtsFailure.of(TtsFailureCode.SYNTHESIS_ENGINE_UNAVAILABLE, "TTS_MODEL_LIFECYCLE_BUSY");
            lastFailure.set(failure);
            fail(onFailure, failure);
            return TtsOperationResult.rejected(failure);
        }
        TtsTextNormalizer.Result normalized = normalizeSpeechResult(request.text());
        if (normalized.text().isBlank()) {
            TtsFailure failure = unspeakable(normalized.removedCharacters(),
                    "TTS_SYNTHESIS_TEXT_EMPTY", "TTS_SYNTHESIS_TEXT_SCRIPT_UNSUPPORTED");
            return reject(failure.code(), failure.message(), onFailure);
        }
        TtsRequest normalizedRequest = new TtsRequest(
                request.requestId(),
                request.groupId(),
                request.envelopeId(),
                request.traceId(),
                normalized.text(),
                request.source(),
                request.playbackPolicy(),
                request.priority(),
                request.voiceProfile()
        );
        return synthesisTaskCoordinator.submit(
                normalizedRequest,
                ttlMillis,
                onAudio,
                onStarted,
                onComplete,
                onFailure
        );
    }

    public TtsOperationResult synthesizeAcknowledged(
            TtsRequest request,
            long ttlMillis,
            String ownerId,
            Consumer<byte[]> onAudio,
            Runnable onStarted,
            Runnable onComplete,
            Consumer<TtsFailure> onFailure
    ) {
        if (!running.get()) {
            return reject(TtsFailureCode.RUNTIME_NOT_RUNNING, "TTS_RUNTIME_NOT_RUNNING", onFailure);
        }
        if (request == null || request.text() == null) {
            return reject(TtsFailureCode.INVALID_REQUEST, "TTS_SYNTHESIS_REQUEST_INVALID", onFailure);
        }
        if (!modelLifecycleCoordinator.allowsSynthesis(request)) {
            return reject(TtsFailureCode.SYNTHESIS_ENGINE_UNAVAILABLE, "TTS_MODEL_LIFECYCLE_BUSY", onFailure);
        }
        TtsTextNormalizer.Result normalized = normalizeSpeechResult(request.text());
        if (normalized.text().isBlank()) {
            TtsFailure failure = unspeakable(normalized.removedCharacters(),
                    "TTS_SYNTHESIS_TEXT_EMPTY", "TTS_SYNTHESIS_TEXT_SCRIPT_UNSUPPORTED");
            return reject(failure.code(), failure.message(), onFailure);
        }
        return synthesisTaskCoordinator.submitAcknowledged(
                withText(request, normalized.text()),
                ttlMillis,
                ownerId,
                onAudio,
                onStarted,
                onComplete,
                onFailure
        );
    }

    public TtsOperationResult acknowledgeSynthesisAudio(String ownerId, TtsAudioAckPayload acknowledgement) {
        if (acknowledgement == null) {
            return TtsOperationResult.rejected(TtsFailure.of(
                    TtsFailureCode.INVALID_REQUEST,
                    "TTS_AUDIO_ACK_INVALID"
            ));
        }
        return synthesisTaskCoordinator.acknowledge(
                ownerId,
                acknowledgement.requestId()
        );
    }

    public TtsControlResult stopAll(String reason) {
        synchronized (speechInputLock) {
            boolean cancelledPreview = modelLifecycleCoordinator.cancelPreparingPreview();
            int stopped = stopPlaybackLocked(reason);
            return TtsControlResult.accepted(TtsControlAction.STOP_ALL,
                    stopped + (cancelledPreview ? 1 : 0));
        }
    }

    private int stopPlayback(String reason) {
        synchronized (speechInputLock) {
            return stopPlaybackLocked(reason);
        }
    }

    private int stopPlaybackLocked(String reason) {
        int synthesisTasks = synthesisTaskCoordinator.cancelAll(reason);
        int speechSessions = speechContexts.size();
        // Cancel through the per-session path so every caller gets its terminal status and an open
        // stream keeps a barrier: a chunk arriving after STOP must not start a headless sentence.
        for (TtsSpeechSessionRef ref : List.copyOf(speechContexts.keySet())) {
            cancelSpeechSession(ref, reason);
        }
        for (TtsSpeechSessionRef ref : speechInputAssembler.openRefs()) {
            markStreamDropped(ref);
        }
        speechInputAssembler.clear();
        speechSessionCoordinator.clear();
        publishSpeechTerminations();
        speechContexts.clear();
        sentenceWorks.clear();
        workSessions.clear();
        preparedSpeech.clear();
        preparingSpeech.clear();
        List<TtsSession> cancelled = sessionManager.cancelAll(reason);
        cancelled.forEach(sessionStatusPublisher);
        synthesisEngine.interrupt();
        playbackController.stopAll(reason);
        playbackBufferTracker.clear();
        publishPlaybackState();
        return speechSessions + synthesisTasks;
    }

    private void markStreamDropped(TtsSpeechSessionRef ref) {
        if (ref == null) {
            return;
        }
        synchronized (speechInputLock) {
            TtsSpeechSessionKey key = ref.key();
            droppedStreams.remove(key);
            droppedStreams.put(key, ref);
            Iterator<TtsSpeechSessionKey> oldest = droppedStreams.keySet().iterator();
            while (droppedStreams.size() > MAX_DROPPED_STREAMS && oldest.hasNext()) {
                oldest.next();
                oldest.remove();
            }
        }
    }

    private boolean isStreamDropped(TtsSpeechSessionKey key) {
        synchronized (speechInputLock) {
            return droppedStreams.containsKey(key);
        }
    }

    private boolean isStreamDropped(TtsSpeechSessionRef ref) {
        if (ref == null) {
            return false;
        }
        synchronized (speechInputLock) {
            return ref.equals(droppedStreams.get(ref.key()));
        }
    }

    private void clearDroppedStream(TtsSpeechSessionRef ref) {
        if (ref == null) {
            return;
        }
        synchronized (speechInputLock) {
            droppedStreams.remove(ref.key(), ref);
        }
    }

    private void clearDroppedStreams() {
        synchronized (speechInputLock) {
            droppedStreams.clear();
        }
    }

    /**
     * Reclaims streams whose caller stopped sending. This is deliberately lazy rather than a timer per
     * stream: nothing needs the slot until another request arrives, and a stalled caller costs no task
     * slot in the meantime.
     *
     * @param now current time; a test can pass a future instant instead of waiting
     */
    void reapIdleStreams(long now) {
        synchronized (speechInputLock) {
            for (TtsSpeechSessionRef ref : speechInputAssembler.idleRefs(now, STREAM_IDLE_TIMEOUT_MILLIS)) {
                speechInputAssembler.endIfIdle(ref, now, STREAM_IDLE_TIMEOUT_MILLIS)
                        .ifPresent(batch -> closeIdleStream(ref, batch));
            }
        }
    }

    /**
     * Ends an idle stream the way its own end packet would: buffered text is flushed and spoken, the
     * session completes, and the key becomes reusable.
     */
    private void closeIdleStream(TtsSpeechSessionRef ref, TtsSpeechInputAssembler.Batch batch) {
        Map<TtsTextNormalizer.Script, Integer> removed = new EnumMap<>(TtsTextNormalizer.Script.class);
        boolean spoke = false;
        for (String sentence : batch.sentences()) {
            TtsTextNormalizer.Result normalized = normalizeSpeechResult(sentence);
            mergeRemoved(removed, normalized);
            if (!normalized.text().isBlank()) {
                speechSessionCoordinator.appendSentence(ref, normalized.text());
                spoke = true;
            }
        }
        // The flushed tail counts like any other packet; its record remains available until finish.
        speechInputAssembler.noteScriptLoss(ref, removed, spoke);
        speechSessionCoordinator.end(ref);
        finishSpeechStream(ref);
        publishSpeechTerminations();
        scheduleNextSpeechSentence();
        scheduleSpeechPreparation();
    }

    private TtsControlResult interruptActive(String reason) {
        synchronized (speechInputLock) {
            TtsSpeechSessionRef ref = speechSessionCoordinator.activeRef().orElse(null);
            if (ref == null) {
                publishPlaybackState();
                return TtsControlResult.accepted(TtsControlAction.STOP_CURRENT, 0);
            }
            cancelSpeechSessionLocked(ref, reason);
            return TtsControlResult.accepted(TtsControlAction.STOP_CURRENT, 1);
        }
    }

    public TtsControlResult stopCurrent(String reason) {
        return interruptActive(reason);
    }

    public TtsControlResult stopRequest(String requestId, String reason) {
        synchronized (speechInputLock) {
            return stopRequestLocked(requestId, reason);
        }
    }

    private TtsControlResult stopRequestLocked(String requestId, String reason) {
        if (requestId == null || requestId.isBlank()) {
            TtsFailure failure = TtsFailure.of(TtsFailureCode.INVALID_REQUEST, "TTS request id is empty");
            lastFailure.set(failure);
            return TtsControlResult.rejected(TtsControlAction.STOP_REQUEST, failure);
        }
        int cancelledSynthesisTasks = synthesisTaskCoordinator.stopRequest(requestId, reason);
        String normalized = requestId.trim();
        String groupPrefix = normalized.endsWith(":") ? normalized : normalized + ":";
        List<TtsSpeechSessionRef> matching = speechContexts.entrySet().stream()
                .filter(entry -> {
                    TtsRequest request = entry.getValue().request;
                    return request.requestId().equals(normalized)
                            || request.requestId().startsWith(groupPrefix)
                            || request.groupId().equals(normalized)
                            || request.groupId().startsWith(groupPrefix);
                })
                .map(Map.Entry::getKey)
                .toList();
        matching.forEach(key -> cancelSpeechSession(key, reason));
        if (matching.isEmpty() && cancelledSynthesisTasks == 0) {
            TtsFailure failure = TtsFailure.of(TtsFailureCode.REQUEST_NOT_FOUND, "TTS request not found: " + requestId.trim());
            lastFailure.set(failure);
            return TtsControlResult.rejected(TtsControlAction.STOP_REQUEST, failure);
        }
        return TtsControlResult.accepted(TtsControlAction.STOP_REQUEST, matching.size() + cancelledSynthesisTasks);
    }

    public TtsControlResult stopSource(TtsRequestSource source, String reason) {
        synchronized (speechInputLock) {
            return stopSourceLocked(source, reason);
        }
    }

    private TtsControlResult stopSourceLocked(TtsRequestSource source, String reason) {
        if (source == null || source.equals(TtsRequestSource.UNKNOWN)) {
            TtsFailure failure = TtsFailure.of(TtsFailureCode.INVALID_REQUEST, "TTS source is invalid");
            lastFailure.set(failure);
            return TtsControlResult.rejected(TtsControlAction.STOP_SOURCE, failure);
        }
        boolean cancelledPreview = TtsRequestSource.PREVIEW.equals(source)
                && modelLifecycleCoordinator.cancelPreparingPreview();
        List<TtsSpeechSessionRef> matching = speechContexts.entrySet().stream()
                .filter(entry -> entry.getValue().request.source().equals(source))
                .map(Map.Entry::getKey)
                .toList();
        matching.forEach(key -> cancelSpeechSession(key, reason));
        int synthesisTasks = synthesisTaskCoordinator.stopSource(source, reason);
        int affected = cancelledPreview && matching.isEmpty() ? 1 : matching.size();
        return TtsControlResult.accepted(TtsControlAction.STOP_SOURCE, affected + synthesisTasks);
    }

    public TtsControlResult reloadModel() {
        TtsOperationResult submitted = modelLifecycleCoordinator.reload(null);
        if (!submitted.accepted()) {
            // A rejected reload must not stop anyone's playback: nothing is going to be reloaded.
            return TtsControlResult.rejected(TtsControlAction.RELOAD_MODEL, submitted.failure());
        }
        TtsControlResult stopResult = stopAll("model reload");
        return TtsControlResult.accepted(TtsControlAction.RELOAD_MODEL, stopResult.affectedSessions());
    }

    public TtsOperationResult reloadModel(Consumer<TtsControlResult> completion) {
        // The switch is what decides whether the call is accepted, so ask it first and stop the audio
        // only afterwards; a busy model lane rejects the reload without side effects.
        TtsControlResult[] stopped = {TtsControlResult.accepted(TtsControlAction.RELOAD_MODEL, 0)};
        TtsOperationResult submitted = modelLifecycleCoordinator.reload(result -> {
            TtsControlResult completed = result.accepted()
                    ? TtsControlResult.accepted(TtsControlAction.RELOAD_MODEL, stopped[0].affectedSessions())
                    : result;
            if (completion != null) {
                completion.accept(completed);
            }
        });
        if (submitted.accepted()) {
            stopped[0] = stopAll("model reload");
        }
        return submitted;
    }

    public boolean canBeginPreview() {
        return running.get() && modelLifecycleCoordinator.canBeginPreview();
    }

    public boolean previewActive() {
        return running.get() && (modelLifecycleCoordinator.previewActive()
                || sessionManager.active().filter(session -> !session.isTerminal()
                && TtsRequestSource.PREVIEW.equals(session.request().source())).isPresent());
    }

    public TtsOperationResult previewWithModel(
            String previewModel,
            TtsRequest request,
            Runnable onComplete,
            Consumer<TtsFailure> onFailure
    ) {
        Optional<TtsBackendSelection> preview = synthesisEngine.selectionFor(previewModel);
        if (preview.isEmpty()) {
            // A name that resolves to nothing fails here, the same way the switch it used to go through did,
            // instead of quietly previewing whatever happens to be loaded.
            TtsFailure failure = TtsFailure.of(TtsFailureCode.SYNTHESIS_ENGINE_UNAVAILABLE,
                    "TTS preview model is not installed");
            fail(onFailure, failure);
            return TtsOperationResult.rejected(failure);
        }
        return previewWithSelection(preview.get(), request, onComplete, onFailure);
    }

    /** The lifecycle coordinator owns the switch and restoration for a single preview. */
    public TtsOperationResult previewWithSelection(
            TtsBackendSelection previewSelection,
            TtsRequest request,
            Runnable onComplete,
            Consumer<TtsFailure> onFailure
    ) {
        if (request == null) {
            TtsFailure failure = TtsFailure.of(TtsFailureCode.INVALID_REQUEST, "TTS preview request is invalid");
            fail(onFailure, failure);
            return TtsOperationResult.rejected(failure);
        }
        AtomicBoolean terminalCallback = new AtomicBoolean(false);
        Consumer<TtsFailure> failOnce = failure -> {
            if (terminalCallback.compareAndSet(false, true)) {
                fail(onFailure, failure);
            }
        };
        Runnable completeOnce = () -> {
            if (terminalCallback.compareAndSet(false, true)) {
                complete(onComplete);
            }
        };
        return modelLifecycleCoordinator.beginExclusivePreview(
                request.requestId(),
                previewSelection,
                () -> stopPlayback("model preview"),
                () -> submit(
                        request,
                        () -> modelLifecycleCoordinator.finishExclusivePreview(request.requestId(), completeOnce, failOnce),
                        synthesisFailure -> modelLifecycleCoordinator.finishExclusivePreview(
                                request.requestId(),
                                () -> failOnce.accept(synthesisFailure),
                                failOnce
                        )
                ),
                failOnce
        );
    }

    @Override
    public void onPlaybackFinished(TtsSession session, IAudioBridge.PlaybackOutcome outcome) {
        if (session == null) {
            return;
        }
        if (outcome == IAudioBridge.PlaybackOutcome.FAILED && !session.isTerminal()) {
            var work = sentenceWorks.get(session);
            var context = work == null ? null : speechContexts.get(work.sessionRef());
            TtsFailure failure = TtsFailure.of(TtsFailureCode.PLAYBACK_FAILED, TtsFailureCode.PLAYBACK_FAILED.name());
            if (context != null) {
                if (failSpeechSession(session, work, context, failure)) {
                    return;
                }
            } else {
                failSession(session, failure);
            }
        }
        TtsSpeechSessionCoordinator.SentenceWork work = sentenceWorks.remove(session);
        if (work != null) {
            workSessions.remove(work, session);
        }
        if (session.isTerminal()) {
            playbackController.clearIfActive(session);
            scheduleNextSpeechSentence();
            return;
        }
        boolean completed = sessionManager.completeIfTracked(session);
        if (completed) {
            sessionStatusPublisher.accept(session);
        }
        playbackController.clearIfActive(session);
        if (!playbackController.isBusy()) {
            playbackBufferTracker.clear();
        }
        speechSessionCoordinator.complete(work);
        publishSpeechTerminations();
        publishPlaybackState();
        scheduleNextSpeechSentence();
    }

    private void scheduleNextSpeechSentence() {
        if (!running.get()) {
            return;
        }
        Optional<TtsSpeechSessionCoordinator.SentenceWork> next = speechSessionCoordinator.poll();
        publishSpeechTerminations();
        if (next.isEmpty()) {
            return;
        }
        TtsSpeechSessionCoordinator.SentenceWork work = next.get();
        SpeechContext context = speechContexts.get(work.sessionRef());
        if (context == null) {
            speechSessionCoordinator.complete(work);
            publishSpeechTerminations();
            scheduleNextSpeechSentence();
            return;
        }
        PreparedSpeech prepared = preparedSpeech.remove(work);
        if (prepared != null) {
            startPreparedPlayback(work, context, prepared);
            return;
        }
        TtsRequest sentenceRequest = withText(context.request, work.text());
        TtsSession session = sessionManager.create(sentenceRequest);
        sentenceWorks.put(session, work);
        workSessions.put(work, session);
        transition(session, TtsSessionState.QUEUED);
        playbackController.enqueue(session);
        ProtocolTaskHandle handle = synthesisScheduler.submit(
                sentenceRequest,
                work,
                () -> runSpeechSentence(session, work, context),
                this::scheduleSpeechPreparation
        );
        if (handle.state() == ProtocolTaskState.REJECTED) {
            playbackController.removeQueued(session);
            TtsFailure failure = TtsFailure.of(TtsFailureCode.QUEUE_FULL, "TTS synthesis queue is full");
            failSpeechSession(session, work, context, failure);
        }
    }

    private void runSpeechSentence(
            TtsSession session,
            TtsSpeechSessionCoordinator.SentenceWork work,
            SpeechContext context
    ) {
        if (!running.get() || session.isTerminal()) {
            return;
        }
        try {
            sessionManager.activate(session);
            if (session.isTerminal()) {
                return;
            }
            transition(session, TtsSessionState.SYNTHESIZING);
            // The sentence must not load the model: a native read belongs to the managed load path under
            // the shared permit, so a lane that was never prepared reports itself here instead of quietly
            // loading on the synthesis thread.
            if (!synthesisEngine.isInitialized()) {
                TtsFailure failure = TtsFailure.of(TtsFailureCode.SYNTHESIS_ENGINE_UNAVAILABLE, "TTS synthesis engine is unavailable");
                failSpeechSession(session, work, context, failure);
                return;
            }
            int sampleRate = synthesisEngine.sampleRate();
            TtsSynthesisMode mode = synthesisPolicy.planPlayback(
                    synthesisEngine.backendSnapshot(),
                    List.of(work.text()),
                    1,
                    playbackBufferTracker.estimate(),
                    work.firstBatch()
            ).mode();
            boolean playbackAlreadyBusy = playbackController.activeSession() != null;
            playbackController.begin(session, sampleRate);
            publishRequestStatus(work.sessionRef(), context.request, TtsRequestStatus.PLAYING, "");
            if (!playbackAlreadyBusy) {
                playbackBufferTracker.begin(sampleRate);
            }
            sessionStatusPublisher.accept(session);
            publishPlaybackState();
            synthesisEngine.synthesize(session.request(), new RuntimeAudioSink(session, mode));
            if (session.isTerminal()) {
                return;
            }
            env.diagnostics().publish(DiagnosticEvent.now(
                    TtsModuleId.VALUE,
                    "SYNTHESIS_COMPLETED",
                    DiagnosticSeverity.INFO,
                    DiagnosticPrivacy.REDACTED,
                    Map.of("requestId", session.request().requestId())
            ));
            if (!session.isTerminal()) {
                playbackController.finish(session);
                sessionStatusPublisher.accept(session);
            }
        } catch (Throwable t) {
            TtsFailure failure = TtsRuntimeFailurePolicy.classify(TtsFailureCode.SYNTHESIS_FAILED, t);
            if (!failSpeechSession(session, work, context, failure)) {
                return;
            }
            env.diagnostics().publish(DiagnosticEvent.now(
                    TtsModuleId.VALUE,
                    "SYNTHESIS_FAILED",
                    DiagnosticSeverity.ERROR,
                    DiagnosticPrivacy.REDACTED,
                    Map.of(
                            "requestId", session.request().requestId(),
                            "failureCode", failure.code().name()
                    )
            ));
            env.error("tts.session.failed: " + session.request().requestId(), t);
            playbackController.stopActive("session failed");
            playbackBufferTracker.clear();
        }
    }

    private void scheduleSpeechPreparation() {
        if (!running.get()
                || synthesisScheduler.isBusy()
                || preparedSpeech.size() + preparingSpeech.size() >= MAX_PREPARED_SPEECH_GROUPS) {
            return;
        }
        List<String> available = speechSessionCoordinator.activePendingSentences();
        if (available.isEmpty()) {
            return;
        }
        int sentenceLimit = Math.max(1, synthesisEngine.contextualSentenceLimit(available));
        TtsSynthesisDecision decision = synthesisPolicy.planPlayback(
                synthesisEngine.backendSnapshot(),
                available,
                sentenceLimit,
                playbackBufferTracker.estimate(),
                false
        );
        Optional<TtsSpeechSessionCoordinator.SentenceWork> reserved = speechSessionCoordinator.reserveActiveBatch(
                decision.sentenceCount()
        );
        if (reserved.isEmpty()) {
            return;
        }
        TtsSpeechSessionCoordinator.SentenceWork work = reserved.get();
        SpeechContext context = speechContexts.get(work.sessionRef());
        if (context == null) {
            return;
        }
        TtsRequest request = withText(context.request, work.text());
        TtsSession session = sessionManager.create(request);
        sentenceWorks.put(session, work);
        workSessions.put(work, session);
        preparingSpeech.add(work);
        transition(session, TtsSessionState.QUEUED);
        ProtocolTaskHandle handle = synthesisScheduler.submit(
                request,
                work,
                () -> runSpeechPreparation(session, work, context, decision.mode()),
                this::scheduleSpeechPreparation
        );
        if (handle.state() == ProtocolTaskState.REJECTED) {
            preparingSpeech.remove(work);
            failSpeechSession(session, work, context,
                    TtsFailure.of(TtsFailureCode.QUEUE_FULL, "TTS synthesis queue is full"));
        }
    }

    private void runSpeechPreparation(
            TtsSession session,
            TtsSpeechSessionCoordinator.SentenceWork work,
            SpeechContext context,
            TtsSynthesisMode mode
    ) {
        if (!running.get() || session.isTerminal()) {
            preparingSpeech.remove(work);
            return;
        }
        try {
            transition(session, TtsSessionState.SYNTHESIZING);
            // Synthesising never loads the model: a native read belongs to the managed load path under the
            // shared permit, so an unprepared lane reports itself instead of loading on this thread.
            if (!synthesisEngine.isInitialized()) {
                failSpeechSession(session, work, context,
                        TtsFailure.of(TtsFailureCode.SYNTHESIS_ENGINE_UNAVAILABLE, "TTS synthesis engine is unavailable"));
                return;
            }
            PreparedAudioSink sink = new PreparedAudioSink(mode, session::isTerminal);
            synthesisEngine.synthesize(session.request(), sink);
            if (session.isTerminal()) {
                return;
            }
            PreparedSpeech prepared = new PreparedSpeech(session, synthesisEngine.sampleRate(), sink.audio());
            preparedSpeech.put(work, prepared);
            if (!speechSessionCoordinator.markReservedReady(work)) {
                preparedSpeech.remove(work, prepared);
                sessionManager.cancel(session, "TTS_SPEECH_RESERVATION_INACTIVE")
                        .ifPresent(sessionStatusPublisher);
                return;
            }
            scheduleNextSpeechSentence();
        } catch (Throwable throwable) {
            TtsFailure failure = TtsRuntimeFailurePolicy.classify(TtsFailureCode.SYNTHESIS_FAILED, throwable);
            failSpeechSession(session, work, context, failure);
        } finally {
            preparingSpeech.remove(work);
        }
    }

    private void startPreparedPlayback(
            TtsSpeechSessionCoordinator.SentenceWork work,
            SpeechContext context,
            PreparedSpeech prepared
    ) {
        TtsSession session = prepared.session();
        if (!running.get() || session.isTerminal()) {
            return;
        }
        sessionManager.activate(session);
        playbackController.enqueue(session);
        boolean playbackAlreadyBusy = playbackController.activeSession() != null;
        playbackController.begin(session, prepared.sampleRate());
        publishRequestStatus(work.sessionRef(), context.request, TtsRequestStatus.PLAYING, "");
        if (!playbackAlreadyBusy) {
            playbackBufferTracker.begin(prepared.sampleRate());
        }
        for (byte[] audio : prepared.audio()) {
            if (playbackController.feed(session, audio)) {
                playbackBufferTracker.recordPcm16Mono(audio);
            }
        }
        playbackController.finish(session);
        sessionStatusPublisher.accept(session);
        publishPlaybackState();
        scheduleSpeechPreparation();
    }

    private boolean failSpeechSession(
            TtsSession session,
            TtsSpeechSessionCoordinator.SentenceWork work,
            SpeechContext context,
            TtsFailure failure
    ) {
        synchronized (speechInputLock) {
            return failSpeechSessionLocked(session, work, context, failure);
        }
    }

    private boolean failSpeechSessionLocked(
            TtsSession session,
            TtsSpeechSessionCoordinator.SentenceWork work,
            SpeechContext context,
            TtsFailure failure
    ) {
        synchronized (context) {
            if (context.isTerminal() || !sessionManager.failIfTracked(session, failure)) {
                return false;
            }
            context.publishStatus(TtsRequestStatus.FAILED, () -> publishRequestStatusPayload(
                    work.sessionRef().key(),
                    context.request,
                    TtsRequestStatus.FAILED,
                    failure.code().name()
            ));
            speechContexts.remove(work.sessionRef(), context);
        }
        lastFailure.set(failure);
        sessionStatusPublisher.accept(session);
        publishPlaybackState();
        sentenceWorks.remove(session);
        workSessions.remove(work, session);
        playbackController.cancel(session, failure.message());
        if (speechInputAssembler.isOpen(work.sessionRef())) {
            markStreamDropped(work.sessionRef());
        }
        speechInputAssembler.cancel(work.sessionRef());
        fail(context.onFailure, failure);
        cancelPreparedSpeech(work.sessionRef(), "TTS speech session failed");
        speechSessionCoordinator.cancel(work.sessionRef());
        speechSessionCoordinator.drainTerminations();
        scheduleNextSpeechSentence();
        return true;
    }

    private void cancelSentenceWork(TtsSpeechSessionCoordinator.SentenceWork work, String reason) {
        if (work == null) {
            return;
        }
        TtsSession session = workSessions.remove(work);
        if (session == null) {
            return;
        }
        sentenceWorks.remove(session);
        preparedSpeech.remove(work);
        preparingSpeech.remove(work);
        SpeechContext context = speechContexts.get(work.sessionRef());
        if (context == null) {
            sessionManager.cancel(session, reason);
        } else {
            synchronized (context) {
                sessionManager.cancel(session, reason);
            }
        }
        playbackController.cancel(session, reason);
        sessionStatusPublisher.accept(session);
        synthesisScheduler.interrupt(work);
        playbackBufferTracker.clear();
        publishPlaybackState();
    }

    private void cancelSpeechSession(TtsSpeechSessionRef ref, String reason) {
        synchronized (speechInputLock) {
            cancelSpeechSessionLocked(ref, reason);
        }
    }

    private void cancelSpeechSessionLocked(TtsSpeechSessionRef ref, String reason) {
        if (ref == null) {
            return;
        }
        boolean openStream = speechInputAssembler.isOpen(ref);
        speechInputAssembler.cancel(ref);
        if (openStream) {
            markStreamDropped(ref);
        } else {
            clearDroppedStream(ref);
        }
        cancelPreparedSpeech(ref, reason);
        speechSessionCoordinator.cancel(ref);
        publishSpeechTerminations();
        scheduleNextSpeechSentence();
    }

    private void publishSpeechTerminations() {
        synchronized (speechInputLock) {
            publishSpeechTerminationsLocked();
        }
    }

    private void publishSpeechTerminationsLocked() {
        for (TtsSpeechSessionCoordinator.Termination termination : speechSessionCoordinator.drainTerminations()) {
            TtsSpeechSessionRef ref = termination.sessionRef();
            if (termination.reason() == TtsSpeechSessionCoordinator.TerminationReason.CANCELLED) {
                cancelPreparedSpeech(ref, "TTS speech session cancelled");
                boolean droppedBeforeTermination = isStreamDropped(ref);
                boolean openStream = speechInputAssembler.isOpen(ref);
                speechInputAssembler.cancel(ref);
                if (openStream || droppedBeforeTermination) {
                    markStreamDropped(ref);
                } else {
                    clearDroppedStream(ref);
                }
            }
            SpeechContext context = speechContexts.get(ref);
            if (context == null) {
                continue;
            }
            TtsRequestStatus terminalStatus = termination.reason() == TtsSpeechSessionCoordinator.TerminationReason.COMPLETED
                    ? TtsRequestStatus.COMPLETED
                    : TtsRequestStatus.CANCELLED;
            synchronized (context) {
                if (!context.publishStatus(terminalStatus, () -> publishRequestStatusPayload(
                        ref.key(),
                        context.request,
                        terminalStatus,
                        terminalStatus == TtsRequestStatus.CANCELLED ? TtsFailureCode.CANCELLED.name() : ""
                ))) {
                    speechContexts.remove(ref, context);
                    continue;
                }
                speechContexts.remove(ref, context);
            }
            if (terminalStatus == TtsRequestStatus.COMPLETED) {
                complete(context.onComplete);
            } else {
                TtsFailure failure = TtsFailure.of(TtsFailureCode.CANCELLED, "TTS speech session cancelled");
                fail(context.onFailure, failure);
            }
        }
    }

    private void cancelPreparedSpeech(TtsSpeechSessionRef ref, String reason) {
        List<TtsSpeechSessionCoordinator.SentenceWork> works = workSessions.keySet().stream()
                .filter(work -> work.sessionRef().equals(ref))
                .toList();
        for (TtsSpeechSessionCoordinator.SentenceWork work : works) {
            cancelSentenceWork(work, reason);
        }
    }

    private void publishRequestStatus(
            TtsSpeechSessionRef ref,
            TtsRequest request,
            TtsRequestStatus status,
            String failureCode
    ) {
        if (ref == null || request == null || status == null) {
            return;
        }
        SpeechContext context = speechContexts.get(ref);
        if (context == null) {
            return;
        }
        context.publishStatus(status, () -> publishRequestStatusPayload(
                ref.key(),
                request.requestId(),
                status,
                failureCode
        ));
    }

    private void publishStandaloneRequestStatus(
            TtsSpeechSessionKey key,
            TtsRequest request,
            TtsRequestStatus status,
            String failureCode
    ) {
        if (key != null && request != null && status != null) {
            publishRequestStatusPayload(key, request.requestId(), status, failureCode);
        }
    }

    private void publishRequestStatusPayload(
            TtsSpeechSessionKey key,
            TtsRequest request,
            TtsRequestStatus status,
            String failureCode
    ) {
        if (key != null && request != null) {
            publishRequestStatusPayload(key, request.requestId(), status, failureCode);
        }
    }

    private void publishRequestStatusPayload(
            TtsSpeechSessionKey key,
            String requestId,
            TtsRequestStatus status,
            String failureCode
    ) {
        if (key == null || requestId == null || status == null) {
            return;
        }
        requestStatusPublisher.accept(TtsRequestStatusPayload.now(
                requestId,
                key.sourceId(),
                key.sessionId(),
                key.turnId(),
                status,
                failureCode
        ));
    }

    private TtsOperationResult reject(
            TtsFailureCode code,
            String message,
            Consumer<TtsFailure> onFailure
    ) {
        TtsFailure failure = TtsFailure.of(code, message);
        lastFailure.set(failure);
        fail(onFailure, failure);
        return TtsOperationResult.rejected(failure);
    }

    private static TtsPlaybackPlacement placementOf(TtsPlaybackPolicy policy) {
        if (policy == null) {
            return TtsPlaybackPlacement.QUEUE_AFTER_SESSION;
        }
        return switch (policy) {
            case DROP_IF_BUSY -> TtsPlaybackPlacement.DROP_IF_BUSY;
            case QUEUE -> TtsPlaybackPlacement.QUEUE_AFTER_SESSION;
            case INSERT_AFTER_SESSION -> TtsPlaybackPlacement.INSERT_AFTER_SESSION;
            case INSERT_AFTER_SENTENCE -> TtsPlaybackPlacement.INSERT_AFTER_SENTENCE;
            case CANCEL_SENTENCE_AND_PLAY -> TtsPlaybackPlacement.CANCEL_SENTENCE_AND_PLAY;
            case CANCEL_SESSION_AND_PLAY, REPLACE_CURRENT -> TtsPlaybackPlacement.CANCEL_SESSION_AND_PLAY;
        };
    }

    private static TtsRequest withText(TtsRequest request, String text) {
        return new TtsRequest(
                request.requestId(),
                request.groupId(),
                request.envelopeId(),
                request.traceId(),
                text,
                request.source(),
                request.playbackPolicy(),
                request.priority(),
                request.voiceProfile()
        );
    }

    private void transition(TtsSession session, TtsSessionState state) {
        session.transition(state);
        sessionStatusPublisher.accept(session);
    }

    private boolean failSession(TtsSession session, TtsFailure failure) {
        TtsFailure effectiveFailure = failure == null ? TtsFailure.of(TtsFailureCode.UNKNOWN, "") : failure;
        if (!sessionManager.failIfTracked(session, effectiveFailure)) {
            return false;
        }
        lastFailure.set(effectiveFailure);
        sessionStatusPublisher.accept(session);
        publishPlaybackState();
        return true;
    }

    private void publishPlaybackState() {
        TtsPlaybackState state = stateOf(sessionManager.active().orElse(null));
        TtsPlaybackState previous = lastPublishedState.getAndSet(state);
        if (previous != state) {
            playbackStatePublisher.accept(state);
        }
    }

    private TtsPlaybackState stateOf(TtsSession session) {
        if (!running.get() || session == null || session.isTerminal()) {
            return TtsPlaybackState.IDLE;
        }
        return alerting(session.request()) ? TtsPlaybackState.ALERTING : TtsPlaybackState.SPEAKING;
    }

    private boolean alerting(TtsRequest request) {
        if (request == null) {
            return false;
        }
        return request.source().equals(TtsRequestSource.ALERT)
                || request.playbackPolicy() == TtsPlaybackPolicy.CANCEL_SENTENCE_AND_PLAY
                || request.playbackPolicy() == TtsPlaybackPolicy.CANCEL_SESSION_AND_PLAY;
    }

    private void complete(Runnable onComplete) {
        if (onComplete != null) {
            onComplete.run();
        }
    }

    private void fail(Consumer<TtsFailure> onFailure, TtsFailure failure) {
        if (onFailure != null) {
            onFailure.accept(failure == null ? TtsFailure.of(TtsFailureCode.UNKNOWN, "") : failure);
        }
    }

    private final class RuntimeAudioSink implements TtsAudioSink {
        private final TtsSession session;
        private final TtsSynthesisMode mode;

        private RuntimeAudioSink(TtsSession session, TtsSynthesisMode mode) {
            this.session = session;
            this.mode = mode == null ? TtsSynthesisMode.FULL : mode;
        }

        @Override
        public boolean isCancellationRequested() {
            return session.isTerminal();
        }

        @Override
        public void accept(byte[] audio) {
            if (playbackController.feed(session, audio)) {
                playbackBufferTracker.recordPcm16Mono(audio);
            }
        }

        @Override
        public TtsSynthesisMode preferredSynthesisMode() {
            return mode;
        }

        @Override
        public TtsPlaybackBufferEstimate playbackBufferEstimate() {
            return playbackBufferTracker.estimate();
        }

        @Override
        public void reportSynthesisMetrics(TtsSynthesisMetrics metrics) {
            synthesisPolicy.record(metrics);
        }
    }

    private final class PreparedAudioSink implements TtsAudioSink {
        private final TtsSynthesisMode mode;
        private final BooleanSupplier cancellationRequested;
        private final List<byte[]> audio = new ArrayList<>();

        private PreparedAudioSink(TtsSynthesisMode mode, BooleanSupplier cancellationRequested) {
            this.mode = mode == null ? TtsSynthesisMode.FULL : mode;
            this.cancellationRequested = cancellationRequested;
        }

        @Override
        public TtsAudioDelivery delivery() {
            return TtsAudioDelivery.PREPARED_PLAYBACK;
        }

        @Override
        public void accept(byte[] chunk) {
            if (chunk != null && chunk.length > 0) {
                audio.add(chunk);
            }
        }

        @Override
        public TtsSynthesisMode preferredSynthesisMode() {
            return mode;
        }

        @Override
        public boolean isCancellationRequested() {
            return cancellationRequested.getAsBoolean();
        }

        @Override
        public TtsPlaybackBufferEstimate playbackBufferEstimate() {
            return playbackBufferTracker.estimate();
        }

        @Override
        public void reportSynthesisMetrics(TtsSynthesisMetrics metrics) {
            synthesisPolicy.record(metrics);
        }

        private List<byte[]> audio() {
            return List.copyOf(audio);
        }
    }

    private record PreparedSpeech(TtsSession session, int sampleRate, List<byte[]> audio) {
        private PreparedSpeech {
            audio = audio == null ? List.of() : List.copyOf(audio);
        }
    }

    /**
     * The single text entry point for synthesis: make the text pronounceable first, then synthesize it.
     *
     * <p>The cleaning itself is pure. This method only adds one duty: when an item id could not be turned into
     * something readable, record a diagnostic, because otherwise the player silently hears a string of
     * unpronounceable characters and nobody knows why.</p>
     *
     * <p>The second input is script coverage, read from the model that is loaded right now rather than from
     * the configured name: a Chinese-only model has no phonemes for English letters and turns them into
     * noise, while a preview or a failed switch can leave a different model running than the settings say.</p>
     */
    private String normalizeSpeech(String rawText) {
        return normalizeSpeechResult(rawText).text();
    }

    /**
     * The same pass, keeping the script-filter count so the caller can name the right failure.
     *
     * <p>Blank input and "this model has no phonemes for that script" both end up with nothing to say; the
     * difference is whose mistake it is, and the caller that shows the reason should not be told the wrong one.</p>
     */
    private TtsTextNormalizer.Result normalizeSpeechResult(String rawText) {
        TtsTextNormalizer.Result result = normalizer.normalizeWithReport(rawText, scriptCoverage());
        if (result.unresolvedIdentifiers() > 0) {
            env.diagnostics().publish(DiagnosticEvent.now(
                    TtsModuleId.VALUE,
                    "TTS_READABLE_IDENTIFIER_UNRESOLVED",
                    DiagnosticSeverity.WARN,
                    DiagnosticPrivacy.REDACTED,
                    Map.of("unresolvedIdentifiers", Integer.toString(result.unresolvedIdentifiers()))
            ));
        }
        return result;
    }

    /**
     * The failure for a request whose text was normalised to nothing.
     *
     * <p>When a declared script is filtered, reporting the result as an empty request would blame the caller
     * for sending text it did send.</p>
     */
    private TtsFailure unspeakable(
            Map<TtsTextNormalizer.Script, Integer> removed,
            String emptyReason,
            String scriptReason
    ) {
        if (totalRemoved(removed) <= 0) {
            return TtsFailure.of(TtsFailureCode.EMPTY_TEXT, emptyReason);
        }
        publishScriptFiltered(removed);
        return TtsFailure.of(TtsFailureCode.TEXT_SCRIPT_UNSUPPORTED, scriptReason);
    }

    /** Records that text was dropped because the loaded model has no phonemes for its script. */
    private void publishScriptFiltered(Map<TtsTextNormalizer.Script, Integer> removed) {
        Map<String, String> attributes = new java.util.LinkedHashMap<>();
        removed.forEach((script, count) -> attributes.put(script.attributeName(), Integer.toString(count)));
        attributes.put("model", activeModelName());
        env.diagnostics().publish(DiagnosticEvent.now(
                TtsModuleId.VALUE,
                "TTS_TEXT_SCRIPT_FILTERED",
                DiagnosticSeverity.WARN,
                DiagnosticPrivacy.PUBLIC,
                attributes
        ));
    }

    private static void mergeRemoved(
            Map<TtsTextNormalizer.Script, Integer> into,
            TtsTextNormalizer.Result result
    ) {
        result.removedCharacters().forEach((script, count) -> into.merge(script, count, Integer::sum));
    }

    private static int totalRemoved(Map<TtsTextNormalizer.Script, Integer> removed) {
        return removed.values().stream().mapToInt(Integer::intValue).sum();
    }


    /**
     * Closes a stream's bookkeeping, reporting it once when it never had a word this model can say.
     *
     * <p>The record and its lifetime belong to the assembler, which also owns the stream: a cancelled or
     * dropped stream takes its record with it, so there is nothing here to keep in sync.</p>
     */
    private void finishSpeechStream(TtsSpeechSessionRef ref) {
        TtsSpeechInputAssembler.ScriptLoss loss = speechInputAssembler.scriptLoss(ref);
        if (loss.silent()) {
            publishScriptFiltered(loss.removedCharacters());
        }
        speechInputAssembler.finish(ref);
    }

    private String activeModelName() {
        TtsBackendSelection selection = synthesisEngine.activeSelection().orElse(null);
        if (!(selection instanceof LocalTtsBackendSelection local) || local.model() == null
                || local.model().modelInfo() == null || local.model().modelInfo().name == null) {
            return "";
        }
        return local.model().modelInfo().name;
    }

    /**
     * Which writing systems the loaded model declares that it can say.
     *
     * <p>Read from the model that is actually running rather than from the configured name: a preview or a
     * failed switch can leave a different model on the backend than the settings say. Unknown coverage keeps
     * the text — an idle or cloud selection has no local script declarations, and deleting characters on a guess
     * would silence a model that could have said them.</p>
     */
    private TtsTextNormalizer.ScriptCoverage scriptCoverage() {
        TtsBackendSelection selection = synthesisEngine.activeSelection().orElse(null);
        if (!(selection instanceof LocalTtsBackendSelection local) || local.model() == null
                || local.model().modelInfo() == null) {
            return TtsTextNormalizer.ScriptCoverage.UNKNOWN;
        }
        return TtsTextNormalizer.ScriptCoverage.fromSupportedScripts(local.model().modelInfo().supportedScripts);
    }

    private static final class SpeechContext {
        private final TtsRequest request;
        private final Runnable onComplete;
        private final Consumer<TtsFailure> onFailure;
        private TtsRequestStatus lastStatus;

        private SpeechContext(TtsRequest request, Runnable onComplete, Consumer<TtsFailure> onFailure) {
            this.request = request;
            this.onComplete = onComplete;
            this.onFailure = onFailure;
        }

        private synchronized boolean publishStatus(TtsRequestStatus next, Runnable publish) {
            if (next == lastStatus) {
                return false;
            }
            if (lastStatus == TtsRequestStatus.COMPLETED
                    || lastStatus == TtsRequestStatus.CANCELLED
                    || lastStatus == TtsRequestStatus.FAILED) {
                return false;
            }
            lastStatus = next;
            if (publish != null) {
                publish.run();
            }
            return true;
        }

        private synchronized boolean isTerminal() {
            return lastStatus == TtsRequestStatus.COMPLETED
                    || lastStatus == TtsRequestStatus.CANCELLED
                    || lastStatus == TtsRequestStatus.FAILED;
        }
    }
}
