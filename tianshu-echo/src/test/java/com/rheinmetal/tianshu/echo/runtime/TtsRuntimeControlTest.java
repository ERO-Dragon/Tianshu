package com.rheinmetal.tianshu.echo.runtime;

import com.rheinmetal.tianshu.echo.contract.TtsTextInputMode;
import com.rheinmetal.tianshu.api.IGameEnvironment;
import com.rheinmetal.tianshu.echo.synthesis.TtsSynthesisEngine;
import com.rheinmetal.tianshu.protocol.Priority;
import com.rheinmetal.tianshu.protocol.runtime.ProtocolExecutorManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CancellationException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TtsRuntimeControlTest {
    private final ProtocolExecutorManager executorManager = new ProtocolExecutorManager(Runnable::run);

    @AfterEach
    void closeExecutor() {
        executorManager.close();
    }

    @Test
    void stopSourceCancelsPureSynthesisOfThatSourceToo() {
        BlockingSynthesisEngine engine = new BlockingSynthesisEngine();
        List<TtsFailure> failures = Collections.synchronizedList(new ArrayList<>());
        TtsRuntime runtime = runtime(engine, new ArrayList<>());
        prepareRuntime(runtime);

        try {
            assertTrue(runtime.synthesize(request("synth-a"), 30_000L, audio -> { }, null,
                    () -> { }, failures::add).accepted());
            assertTrue(engine.awaitStarted());

            TtsControlResult result = runtime.stopSource(TtsRequestSource.of("module.dubhe"), "source stop");

            assertEquals(1, result.affectedSessions(), "STOP_SOURCE must cover pure synthesis, not only playback");
            assertTrue(failures.stream().anyMatch(failure -> failure.code() == TtsFailureCode.CANCELLED),
                    "the cancelled synthesis must be reported to its caller");
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            org.junit.jupiter.api.Assertions.fail(exception);
        } finally {
            runtime.stop();
        }
    }

    @Test
    void submitStreamRejectsWhenRuntimeIsNotRunning() {
        CountingSynthesisEngine engine = new CountingSynthesisEngine();
        TtsRuntime runtime = runtime(engine, new ArrayList<>());
        TtsOperationResult result = runtime.submitSpeech(
                streamKey("stream-1"),
                com.rheinmetal.tianshu.echo.contract.TtsTextInputMode.RAW_TEXT_STREAM,
                true,
                request("stream-1", "hello")
        );

        assertFalse(result.accepted());
        assertEquals(TtsFailureCode.RUNTIME_NOT_RUNNING, result.failure().code());
        assertEquals(0, engine.invocations.get());
    }

    @Test
    void submitStreamRejectsNullChunkWhenRunning() {
        CountingSynthesisEngine engine = new CountingSynthesisEngine();
        TtsRuntime runtime = runtime(engine, new ArrayList<>());
        prepareRuntime(runtime);
        TtsOperationResult result = runtime.submitSpeech(
                streamKey("stream-1"),
                com.rheinmetal.tianshu.echo.contract.TtsTextInputMode.RAW_TEXT_STREAM,
                true,
                null
        );

        assertFalse(result.accepted());
        assertEquals(TtsFailureCode.INVALID_REQUEST, result.failure().code());
    }

    @Test
    void submitStreamBuffersPartialTextUntilFinalChunk() throws Exception {
        CountingSynthesisEngine engine = new CountingSynthesisEngine();
        List<TtsSession> statuses = Collections.synchronizedList(new ArrayList<>());
        TtsRuntime runtime = runtime(engine, statuses);
        prepareRuntime(runtime);

        TtsOperationResult first = runtime.submitSpeech(
                streamKey("stream-1"),
                com.rheinmetal.tianshu.echo.contract.TtsTextInputMode.RAW_TEXT_STREAM,
                false,
                request("stream-1", "hello")
        );
        TtsOperationResult last = runtime.submitSpeech(
                streamKey("stream-1"),
                com.rheinmetal.tianshu.echo.contract.TtsTextInputMode.RAW_TEXT_STREAM,
                true,
                request("stream-1", " world")
        );

        assertTrue(first.accepted());
        assertTrue(last.accepted());
        assertTrue(engine.awaitInvocations(1));
        assertEquals("hello world", engine.lastText.get());
        assertTrue(statuses.stream().anyMatch(session -> session.request().requestId().equals("stream-1")));
    }

    @Test
    void synthesizeFullReturnsAudioWithoutCreatingPlaybackSession() throws Exception {
        CountingSynthesisEngine engine = new CountingSynthesisEngine();
        List<TtsSession> statuses = Collections.synchronizedList(new ArrayList<>());
        TtsRuntime runtime = runtime(engine, statuses);
        prepareRuntime(runtime);
        List<byte[]> chunks = Collections.synchronizedList(new ArrayList<>());
        java.util.concurrent.CountDownLatch completed = new java.util.concurrent.CountDownLatch(1);

        TtsOperationResult result = runtime.synthesize(
                request("synth-only"),
                30_000L,
                chunks::add,
                null,
                completed::countDown,
                null
        );

        assertTrue(result.accepted());
        assertTrue(completed.await(2L, TimeUnit.SECONDS));
        assertEquals(1, chunks.size());
        assertEquals(2, chunks.get(0).length);
        assertTrue(statuses.isEmpty());
        assertEquals(1, engine.invocations.get());
    }

    @Test
    void localSpeakDoesNotCancelActiveSynthesisTask() throws Exception {
        BlockingSynthesisEngine engine = new BlockingSynthesisEngine();
        List<TtsSession> statuses = Collections.synchronizedList(new ArrayList<>());
        TtsRuntime runtime = runtime(engine, statuses);
        prepareRuntime(runtime);
        AtomicReference<TtsFailure> taskFailure = new AtomicReference<>();
        CountDownLatch failed = new CountDownLatch(1);
        CountDownLatch completed = new CountDownLatch(1);

        runtime.synthesize(
                request("synthesis-task", "first. second."),
                30_000L,
                null,
                null,
                completed::countDown,
                failure -> {
                    taskFailure.set(failure);
                    failed.countDown();
                }
        );
        assertTrue(engine.awaitStarted());

        TtsOperationResult speakResult = runtime.submit(request("local-speak"), null, null);

        assertTrue(speakResult.accepted());
        assertFalse(failed.await(150L, TimeUnit.MILLISECONDS));
        engine.release();
        assertTrue(completed.await(2L, TimeUnit.SECONDS));
        assertEquals(null, taskFailure.get());
        assertTrue(engine.awaitInvocations(3));
        assertEquals(List.of(
                "synthesis-task:first.",
                "local-speak:hello",
                "synthesis-task:second."
        ), engine.invocationOrder());
        assertTrue(awaitState(statuses, "local-speak", TtsSessionState.COMPLETED));
    }

    @Test
    void queuedSynthesisTaskExpiresBeforeItStarts() throws Exception {
        BlockingSynthesisEngine engine = new BlockingSynthesisEngine();
        TtsRuntime runtime = runtime(engine, Collections.synchronizedList(new ArrayList<>()));
        prepareRuntime(runtime);
        AtomicReference<TtsFailure> expiredFailure = new AtomicReference<>();
        CountDownLatch expired = new CountDownLatch(1);

        runtime.synthesize(request("blocking-task"), 30_000L, null, null, null, null);
        assertTrue(engine.awaitStarted());
        runtime.synthesize(
                request("short-lived-task"),
                1_000L,
                null,
                null,
                null,
                failure -> {
                    expiredFailure.set(failure);
                    expired.countDown();
                }
        );

        Thread.sleep(1_150L);
        engine.release();

        assertTrue(expired.await(2L, TimeUnit.SECONDS));
        assertEquals(TtsFailureCode.EXPIRED, expiredFailure.get().code());
    }

    @Test
    void stopRequestCancelsQueuedSynthesisTask() throws Exception {
        BlockingSynthesisEngine engine = new BlockingSynthesisEngine();
        TtsRuntime runtime = runtime(engine, Collections.synchronizedList(new ArrayList<>()));
        prepareRuntime(runtime);
        AtomicReference<TtsFailure> taskFailure = new AtomicReference<>();
        CountDownLatch failed = new CountDownLatch(1);

        runtime.synthesize(request("blocking-task"), 30_000L, null, null, null, null);
        assertTrue(engine.awaitStarted());
        runtime.synthesize(
                request("queued-task"),
                30_000L,
                null,
                null,
                null,
                failure -> {
                    taskFailure.set(failure);
                    failed.countDown();
                }
        );

        TtsControlResult result = runtime.stopRequest("queued-task", "cancel queued synthesis");
        engine.release();

        assertTrue(result.accepted());
        assertEquals(1, result.affectedSessions());
        assertTrue(failed.await(2L, TimeUnit.SECONDS));
        assertEquals(TtsFailureCode.CANCELLED, taskFailure.get().code());
        assertFalse(engine.awaitInvocations(2, 150));
    }

    @Test
    void stopAllCancelsQueuedAndRunningSessions() throws Exception {
        BlockingSynthesisEngine engine = new BlockingSynthesisEngine();
        List<TtsSession> statuses = Collections.synchronizedList(new ArrayList<>());
        TtsRuntime runtime = runtime(engine, statuses);
        prepareRuntime(runtime);

        runtime.submit(request("running"), null, null);
        assertTrue(engine.awaitStarted());
        runtime.submit(request("queued"), null, null);

        TtsControlResult result = runtime.stopAll("stop all");
        engine.release();

        assertTrue(result.accepted());
        assertEquals(2, result.affectedSessions());
        assertTrue(awaitState(statuses, "running", TtsSessionState.CANCELLED));
    }

    @Test
    void stopRequestCancelsAllDerivedStreamSessions() throws Exception {
        BlockingSynthesisEngine engine = new BlockingSynthesisEngine();
        List<TtsSession> statuses = Collections.synchronizedList(new ArrayList<>());
        TtsRuntime runtime = runtime(engine, statuses);
        prepareRuntime(runtime);

        runtime.submit(request("stream-1:part-a"), null, null);
        assertTrue(engine.awaitStarted());
        runtime.submit(request("stream-1:part-b"), null, null);

        TtsControlResult result = runtime.stopRequest("stream-1", "stop stream");
        engine.release();

        assertTrue(result.accepted());
        assertEquals(2, result.affectedSessions());
        assertTrue(awaitState(statuses, "stream-1:part-a", TtsSessionState.CANCELLED));
        assertTrue(awaitState(statuses, "stream-1:part-b", TtsSessionState.CANCELLED));
    }

    @Test
    void stopRequestBlocksLaterChunksFromSameStreamUntilEnd() throws Exception {
        BlockingSynthesisEngine engine = new BlockingSynthesisEngine();
        List<TtsSession> statuses = Collections.synchronizedList(new ArrayList<>());
        TtsRuntime runtime = runtime(engine, statuses);
        prepareRuntime(runtime);

        runtime.submitSpeech(
                streamKey("stream-1"),
                com.rheinmetal.tianshu.echo.contract.TtsTextInputMode.RAW_TEXT_STREAM,
                false,
                request("stream-1:part-a", "first sentence.")
        );
        assertTrue(engine.awaitStarted());

        TtsControlResult stop = runtime.stopRequest("stream-1", "stop stream");
        TtsOperationResult ignored = runtime.submitSpeech(
                streamKey("stream-1"),
                com.rheinmetal.tianshu.echo.contract.TtsTextInputMode.RAW_TEXT_STREAM,
                false,
                request("stream-1", "second sentence.")
        );
        TtsOperationResult end = runtime.submitSpeech(
                streamKey("stream-1"),
                com.rheinmetal.tianshu.echo.contract.TtsTextInputMode.RAW_TEXT_STREAM,
                true,
                request("stream-1", "")
        );
        engine.release();

        assertTrue(stop.accepted());
        assertTrue(ignored.accepted());
        assertTrue(end.accepted());
        assertEquals(1, engine.invocations.get());
        synchronized (statuses) {
            assertTrue(statuses.stream().anyMatch(session ->
                    session.request().requestId().startsWith("stream-1")
                            && session.state() == TtsSessionState.CANCELLED));
        }
    }

    @Test
    void stopCurrentCancelsOnlyActiveSessionAndKeepsQueue() throws Exception {
        BlockingSynthesisEngine engine = new BlockingSynthesisEngine();
        List<TtsSession> statuses = Collections.synchronizedList(new ArrayList<>());
        TtsRuntime runtime = runtime(engine, statuses);
        prepareRuntime(runtime);

        runtime.submit(request("running"), null, null);
        assertTrue(engine.awaitStarted());
        runtime.submit(request("queued"), null, null);

        TtsControlResult result = runtime.stopCurrent("stop current");
        engine.release();

        assertTrue(result.accepted());
        assertEquals(TtsControlAction.STOP_CURRENT, result.action());
        assertEquals(1, result.affectedSessions());
        assertTrue(awaitState(statuses, "running", TtsSessionState.CANCELLED));
        assertTrue(engine.awaitInvocations(2));
        assertTrue(awaitState(statuses, "queued", TtsSessionState.COMPLETED));
    }

    @Test
    void synthesisFailureMarksSessionFailedAndCallsFailureHandler() throws Exception {
        FailingSynthesisEngine engine = new FailingSynthesisEngine();
        List<TtsSession> statuses = Collections.synchronizedList(new ArrayList<>());
        TtsRuntime runtime = runtime(engine, statuses);
        prepareRuntime(runtime);
        AtomicReference<TtsFailure> failureRef = new AtomicReference<>();

        TtsOperationResult result = runtime.submit(request("failing"), null, failureRef::set);

        assertTrue(result.accepted());
        assertTrue(awaitState(statuses, "failing", TtsSessionState.FAILED));
        assertEquals(TtsFailureCode.SYNTHESIS_FAILED, failureRef.get().code());
    }

    @Test
    void cancellationRemainsTerminalWhenTheBackendReportsItsLateCancellation() throws Exception {
        CountDownLatch synthesisStarted = new CountDownLatch(1);
        CountDownLatch finishSynthesis = new CountDownLatch(1);
        CountDownLatch synthesisReturned = new CountDownLatch(1);
        List<com.rheinmetal.tianshu.echo.contract.TtsRequestStatusPayload> requestStatuses =
                Collections.synchronizedList(new ArrayList<>());
        TtsSynthesisEngine engine = new CountingSynthesisEngine() {
            @Override
            public void synthesize(TtsRequest request, com.rheinmetal.tianshu.echo.synthesis.TtsAudioSink sink) {
                synthesisStarted.countDown();
                try {
                    finishSynthesis.await(2L, TimeUnit.SECONDS);
                    throw new CancellationException("codec worker observed the stop after synthesis was cancelled");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(interrupted);
                } finally {
                    synthesisReturned.countDown();
                }
            }

            @Override
            public void interrupt() {
                // Hold the backend until the test confirms that cancellation was already published.
            }
        };
        TtsRuntime runtime = new TtsRuntime(
                new FakeGameEnvironment(),
                executorManager,
                engine,
                new LoopbackAudioBridge(),
                ignored -> { },
                ignored -> { },
                requestStatuses::add
        );
        prepareRuntime(runtime);

        try {
            TtsOperationResult submitted = runtime.submitSpeech(
                    streamKey("late-cancel"),
                    TtsTextInputMode.DOCUMENT,
                    true,
                    request("late-cancel", "A sentence to cancel.")
            );
            assertTrue(submitted.accepted());
            assertTrue(synthesisStarted.await(2L, TimeUnit.SECONDS));

            TtsControlResult stopped = runtime.stopRequest("late-cancel", "stop playback");
            assertTrue(stopped.accepted());
            assertTrue(requestStatuses.stream().anyMatch(status ->
                    status.status() == com.rheinmetal.tianshu.echo.contract.TtsRequestStatus.CANCELLED));

            finishSynthesis.countDown();
            assertTrue(synthesisReturned.await(2L, TimeUnit.SECONDS));
            long deadline = System.currentTimeMillis() + 2_000L;
            while (System.currentTimeMillis() < deadline) {
                synchronized (requestStatuses) {
                    if (requestStatuses.stream().anyMatch(status ->
                            status.status() == com.rheinmetal.tianshu.echo.contract.TtsRequestStatus.FAILED)) {
                        break;
                    }
                }
                Thread.sleep(10L);
            }

            synchronized (requestStatuses) {
                assertEquals(1, requestStatuses.stream().filter(status ->
                        status.status() == com.rheinmetal.tianshu.echo.contract.TtsRequestStatus.CANCELLED).count());
                assertEquals(0, requestStatuses.stream().filter(status ->
                        status.status() == com.rheinmetal.tianshu.echo.contract.TtsRequestStatus.FAILED).count());
            }
            assertEquals(TtsFailureCode.UNKNOWN, runtime.snapshot().lastFailureCode());
        } finally {
            finishSynthesis.countDown();
            runtime.stop();
        }
    }

    @Test
    void requestStatusPublicationKeepsConcurrentTransitionsInOrder() throws Exception {
        CountDownLatch queuedPublisherEntered = new CountDownLatch(1);
        CountDownLatch releaseQueuedPublisher = new CountDownLatch(1);
        List<com.rheinmetal.tianshu.echo.contract.TtsRequestStatus> published =
                Collections.synchronizedList(new ArrayList<>());
        TtsRuntime runtime = new TtsRuntime(
                new FakeGameEnvironment(),
                executorManager,
                new CountingSynthesisEngine(),
                new LoopbackAudioBridge(),
                ignored -> { },
                ignored -> { },
                payload -> {
                    published.add(payload.status());
                    if (payload.status() == com.rheinmetal.tianshu.echo.contract.TtsRequestStatus.QUEUED) {
                        queuedPublisherEntered.countDown();
                        try {
                            releaseQueuedPublisher.await(2L, TimeUnit.SECONDS);
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            throw new IllegalStateException(interrupted);
                        }
                    }
                }
        );
        prepareRuntime(runtime);

        // Keep the request queued. A complete sentence could legitimately start playing before cancellation.
        Thread submitter = new Thread(() -> runtime.submitSpeech(
                streamKey("status-order"),
                TtsTextInputMode.RAW_TEXT_STREAM,
                false,
                request("status-order", "A sentence")), "tts-status-order-submit");
        Thread canceller = new Thread(() -> runtime.stopRequest("status-order", "status ordering test"),
                "tts-status-order-cancel");

        try {
            submitter.start();
            assertTrue(queuedPublisherEntered.await(2L, TimeUnit.SECONDS));
            canceller.start();
            assertTrue(awaitBlocked(canceller), "terminal status must wait for the queued status publication");

            synchronized (published) {
                assertEquals(List.of(com.rheinmetal.tianshu.echo.contract.TtsRequestStatus.QUEUED), published);
            }

            releaseQueuedPublisher.countDown();
            submitter.join(2_000L);
            canceller.join(2_000L);
            assertFalse(submitter.isAlive());
            assertFalse(canceller.isAlive());
            synchronized (published) {
                assertEquals(List.of(
                        com.rheinmetal.tianshu.echo.contract.TtsRequestStatus.QUEUED,
                        com.rheinmetal.tianshu.echo.contract.TtsRequestStatus.CANCELLED
                ), published);
            }
        } finally {
            releaseQueuedPublisher.countDown();
            runtime.stop();
        }
    }

    @Test
    void reusingLogicalKeyKeepsOlderAndNewerRequestLifetimesSeparate() throws Exception {
        BlockingSynthesisEngine engine = new BlockingSynthesisEngine();
        List<com.rheinmetal.tianshu.echo.contract.TtsRequestStatusPayload> statuses =
                Collections.synchronizedList(new ArrayList<>());
        TtsRuntime runtime = new TtsRuntime(
                new FakeGameEnvironment(),
                executorManager,
                engine,
                new LoopbackAudioBridge(),
                ignored -> { },
                ignored -> { },
                statuses::add
        );
        prepareRuntime(runtime);

        try {
            assertTrue(runtime.submitSpeech(
                    streamKey("reused-key"),
                    TtsTextInputMode.DOCUMENT,
                    true,
                    request("first-generation", "First."))
                    .accepted());
            assertTrue(engine.awaitStarted());
            assertTrue(runtime.submitSpeech(
                    streamKey("reused-key"),
                    TtsTextInputMode.DOCUMENT,
                    true,
                    request("second-generation", "Second."))
                    .accepted());

            assertTrue(runtime.stopRequest("first-generation", "cancel older generation").accepted());
            engine.release();

            assertTrue(engine.awaitInvocations(2));
            assertTrue(awaitRequestStatus(
                    statuses,
                    "second-generation",
                    com.rheinmetal.tianshu.echo.contract.TtsRequestStatus.COMPLETED
            ));
            synchronized (statuses) {
                assertTrue(statuses.stream().anyMatch(status ->
                        status.requestId().equals("first-generation")
                                && status.status() == com.rheinmetal.tianshu.echo.contract.TtsRequestStatus.CANCELLED));
            }
        } finally {
            engine.release();
            runtime.stop();
        }
    }

    private static void prepareRuntime(TtsRuntime runtime) {
        CountDownLatch prepared = new CountDownLatch(1);
        TtsOperationResult result = runtime.prepare(initialized -> prepared.countDown());
        assertTrue(result.accepted());
        try {
            assertTrue(prepared.await(2, TimeUnit.SECONDS));
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted while preparing TTS runtime", exception);
        }
    }

    private TtsRuntime runtime(TtsSynthesisEngine engine, List<TtsSession> statuses) {
        return new TtsRuntime(new FakeGameEnvironment(), executorManager, engine, new LoopbackAudioBridge(), statuses::add, ignored -> {});
    }

    private static TtsRequest request(String requestId) {
        return request(requestId, "hello");
    }

    private static TtsRequest request(String requestId, String text) {
        return new TtsRequest(requestId, requestId, requestId, requestId, text, TtsRequestSource.of("module.dubhe"), TtsPlaybackPolicy.QUEUE, Priority.NORMAL, TtsVoiceProfile.defaults());
    }

    private static TtsSpeechSessionKey streamKey(String streamId) {
        return TtsSpeechSessionKey.of("module.dubhe", 0L, 0, streamId);
    }

    private static boolean awaitState(List<TtsSession> statuses, String requestId, TtsSessionState state) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 2000L;
        while (System.currentTimeMillis() < deadline) {
            synchronized (statuses) {
                if (statuses.stream().anyMatch(session -> session.request().requestId().equals(requestId) && session.state() == state)) {
                    return true;
                }
            }
            Thread.sleep(10L);
        }
        return false;
    }

    private static boolean awaitBlocked(Thread thread) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 2_000L;
        while (System.currentTimeMillis() < deadline) {
            if (thread.getState() == Thread.State.BLOCKED) {
                return true;
            }
            if (!thread.isAlive()) {
                return false;
            }
            Thread.sleep(1L);
        }
        return thread.getState() == Thread.State.BLOCKED;
    }

    private static boolean awaitRequestStatus(
            List<com.rheinmetal.tianshu.echo.contract.TtsRequestStatusPayload> statuses,
            String requestId,
            com.rheinmetal.tianshu.echo.contract.TtsRequestStatus status
    ) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 2_000L;
        while (System.currentTimeMillis() < deadline) {
            synchronized (statuses) {
                if (statuses.stream().anyMatch(payload ->
                        payload.requestId().equals(requestId) && payload.status() == status)) {
                    return true;
                }
            }
            Thread.sleep(10L);
        }
        return false;
    }

    private static class CountingSynthesisEngine implements TtsSynthesisEngine {
        protected final AtomicInteger invocations = new AtomicInteger();
        protected final AtomicReference<String> lastText = new AtomicReference<>("");
        protected final List<String> invocationOrder = Collections.synchronizedList(new ArrayList<>());

        @Override
        public boolean initialize() {
            return true;
        }

        @Override
        public boolean isInitialized() {
            return true;
        }

        @Override
        public boolean isAutoregressive() {
            return false;
        }

        @Override
        public int sampleRate() {
            return 24000;
        }

        @Override
        public TtsBackendSnapshot backendSnapshot() {
            return TtsBackendSnapshot.unavailable();
        }

        @Override
        public boolean useModel(String modelName) {
            return true;
        }

        @Override
        public void synthesize(TtsRequest request, com.rheinmetal.tianshu.echo.synthesis.TtsAudioSink sink) {
            lastText.set(request.text());
            invocationOrder.add(request.requestId() + ":" + request.text());
            invocations.incrementAndGet();
            sink.accept(new byte[]{1, 2});
        }

        @Override
        public void interrupt() {
        }

        @Override
        public void shutdown() {
        }

        boolean awaitInvocations(int expected) throws InterruptedException {
            return awaitInvocations(expected, 2000L);
        }

        boolean awaitInvocations(int expected, long timeoutMillis) throws InterruptedException {
            long deadline = System.currentTimeMillis() + timeoutMillis;
            while (System.currentTimeMillis() < deadline) {
                if (invocations.get() >= expected) {
                    return true;
                }
                Thread.sleep(10L);
            }
            return invocations.get() >= expected;
        }

        List<String> invocationOrder() {
            synchronized (invocationOrder) {
                return List.copyOf(invocationOrder);
            }
        }
    }

    private static final class BlockingSynthesisEngine extends CountingSynthesisEngine {
        private final java.util.concurrent.CountDownLatch started = new java.util.concurrent.CountDownLatch(1);
        private final java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);

        @Override
        public void synthesize(TtsRequest request, com.rheinmetal.tianshu.echo.synthesis.TtsAudioSink sink) {
            super.lastText.set(request.text());
            super.invocationOrder.add(request.requestId() + ":" + request.text());
            invocations.incrementAndGet();
            started.countDown();
            try {
                release.await(2L, TimeUnit.SECONDS);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
            sink.accept(new byte[]{1, 2});
        }

        @Override
        public void interrupt() {
            release.countDown();
        }

        boolean awaitStarted() throws InterruptedException {
            return started.await(2L, TimeUnit.SECONDS);
        }

        void release() {
            release.countDown();
        }
    }

    private static final class FailingSynthesisEngine extends CountingSynthesisEngine {
        @Override
        public void synthesize(TtsRequest request, com.rheinmetal.tianshu.echo.synthesis.TtsAudioSink sink) {
            invocations.incrementAndGet();
            throw new IllegalStateException("boom");
        }
    }

    private static final class FakeGameEnvironment implements IGameEnvironment {
        @Override public void executeOnMainThread(Runnable task) { task.run(); }
        @Override public Path getGameDirectory() { return Path.of("."); }
        @Override public boolean isClientSide() { return true; }
        @Override public void openFolder(Path dir) {}
        @Override public void info(String msg) {}
        @Override public void warn(String msg) {}
        @Override public void error(String msg, Throwable t) {}
        @Override public com.rheinmetal.tianshu.api.diagnostics.DiagnosticSink diagnostics() { return com.rheinmetal.tianshu.api.diagnostics.DiagnosticSink.NOOP; }
    }
}
