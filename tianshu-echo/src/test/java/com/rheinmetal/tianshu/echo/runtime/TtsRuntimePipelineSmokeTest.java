package com.rheinmetal.tianshu.echo.runtime;

import com.rheinmetal.tianshu.echo.contract.TtsTextInputMode;
import com.rheinmetal.tianshu.api.IAudioBridge;
import com.rheinmetal.tianshu.api.IGameEnvironment;
import com.rheinmetal.tianshu.echo.synthesis.TtsAudioDelivery;
import com.rheinmetal.tianshu.echo.synthesis.TtsBackendType;
import com.rheinmetal.tianshu.echo.synthesis.TtsSynthesisEngine;
import com.rheinmetal.tianshu.echo.synthesis.TtsSynthesisMode;
import com.rheinmetal.tianshu.protocol.Priority;
import com.rheinmetal.tianshu.protocol.runtime.ProtocolExecutorManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TtsRuntimePipelineSmokeTest {
    private final ProtocolExecutorManager executorManager = new ProtocolExecutorManager(Runnable::run);

    @AfterEach
    void closeExecutor() {
        executorManager.close();
    }

    @Test
    void startsNextSessionOnlyAfterPreviousPlaybackSentenceBoundary() throws Exception {
        PipelineEngine engine = new PipelineEngine();
        SlowAudioBridge audioBridge = new SlowAudioBridge();
        TtsRuntime runtime = new TtsRuntime(new FakeGameEnvironment(), executorManager, engine, audioBridge, ignored -> {}, ignored -> {});
        prepareRuntime(runtime);

        runtime.submit(request("long-1", "这是一句比较长的回复，用来制造足够长的播放缓冲。"), null, null);
        runtime.submit(request("short-1", "好的。"), null, null);
        runtime.submit(request("long-2", "接下来再补充一句较长的说明，验证长短句交叉时队列依然稳定。"), null, null);
        runtime.submit(request("short-2", "完成。"), null, null);

        assertTrue(engine.awaitInvocations(4), "all sessions should be synthesized");
        assertTrue(audioBridge.awaitFirstFinish(), "first playback should finish");

        long secondStartedAt = engine.startedAt("short-1");
        long firstFinishedAt = audioBridge.firstFinishedAt();
        assertTrue(secondStartedAt > 0L, "second session did not start");
        assertTrue(firstFinishedAt > 0L, "first playback did not finish");
        assertTrue(secondStartedAt >= firstFinishedAt, "next session must wait for the previous playback sentence boundary");
        assertEquals(TtsSynthesisMode.STREAMING, engine.modeOf("long-1"));
        assertEquals(TtsSynthesisMode.STREAMING, engine.modeOf("short-1"));

        runtime.stopAll("test done");
    }

    @Test
    void interruptRequestPreemptsQueuedSpeechAfterCancellingCurrentPlayback() throws Exception {
        PipelineEngine engine = new PipelineEngine();
        SlowAudioBridge audioBridge = new SlowAudioBridge();
        List<TtsSession> statuses = java.util.Collections.synchronizedList(new ArrayList<>());
        TtsRuntime runtime = new TtsRuntime(new FakeGameEnvironment(), executorManager, engine, audioBridge, statuses::add, ignored -> {});
        prepareRuntime(runtime);

        runtime.submit(request("long-1", "long playback"), null, null);
        assertTrue(engine.awaitInvocations(1), "first speech should be synthesized");
        assertTrue(audioBridge.awaitFeedCount(1), "first speech should start playback");

        runtime.submit(request("short-1", "queued speech"), null, null);
        assertTrue(engine.awaitInvocations(2), "queued speech should be synthesized before alert arrives");

        runtime.submit(interruptRequest("interrupt", "interrupt speech"), null, null);
        assertTrue(engine.awaitInvocations(3), "interrupt request should be synthesized");
        assertTrue(audioBridge.awaitFeedCount(3), "interrupt and queued speech should be played");

        assertEquals(List.of(1, 2, 9), audioBridge.playedMarkers());
        assertTrue(statuses.stream().noneMatch(session -> session.request().requestId().equals("long-1") && session.state() == TtsSessionState.CANCELLED));
        assertTrue(statuses.stream().anyMatch(session -> session.request().requestId().equals("short-1") && session.state() == TtsSessionState.CANCELLED));

        runtime.stopAll("test done");
    }

    @Test
    void interruptRequestCanInterruptAnotherInterruptRequest() throws Exception {
        PipelineEngine engine = new PipelineEngine();
        SlowAudioBridge audioBridge = new SlowAudioBridge();
        List<TtsSession> statuses = java.util.Collections.synchronizedList(new ArrayList<>());
        TtsRuntime runtime = new TtsRuntime(new FakeGameEnvironment(), executorManager, engine, audioBridge, statuses::add, ignored -> {});
        prepareRuntime(runtime);

        runtime.submit(interruptRequest("interrupt-1", "first interrupt"), null, null);
        assertTrue(engine.awaitInvocations(1), "first interrupt request should be synthesized");
        assertTrue(audioBridge.awaitFeedCount(1), "first interrupt request should start playback");

        runtime.submit(interruptRequest("interrupt-2", "second interrupt"), null, null);
        assertTrue(engine.awaitInvocations(2), "second interrupt request should be synthesized");
        assertTrue(audioBridge.awaitFeedCount(2), "second interrupt request should play after interrupting first");

        assertEquals(List.of(9, 8), audioBridge.playedMarkers());
        assertTrue(statuses.stream().anyMatch(session -> session.request().requestId().equals("interrupt-1") && session.state() == TtsSessionState.CANCELLED));
        assertTrue(statuses.stream().noneMatch(session -> session.request().requestId().equals("interrupt-2") && session.state() == TtsSessionState.CANCELLED));

        runtime.stopAll("test done");
    }

    @Test
    void preparesAvailableFollowupSentencesBeforeCurrentAudioFinishes() throws Exception {
        PipelineEngine engine = new PipelineEngine(true);
        SlowAudioBridge audioBridge = new SlowAudioBridge();
        TtsRuntime runtime = new TtsRuntime(new FakeGameEnvironment(), executorManager, engine, audioBridge, ignored -> {}, ignored -> {});
        prepareRuntime(runtime);
        TtsSpeechSessionKey key = TtsSpeechSessionKey.of("module.dubhe", 61L, 1, "context");

        runtime.submitSpeech(key, com.rheinmetal.tianshu.echo.contract.TtsTextInputMode.SENTENCE_STREAM, false,
                request("context", "第一句。"));
        assertTrue(engine.awaitText("第一句。"));
        runtime.submitSpeech(key, com.rheinmetal.tianshu.echo.contract.TtsTextInputMode.SENTENCE_STREAM, false,
                request("context", "第二句。"));
        runtime.submitSpeech(key, com.rheinmetal.tianshu.echo.contract.TtsTextInputMode.SENTENCE_STREAM, true,
                request("context", "第三句。"));
        engine.releaseFirstSynthesis();

        assertTrue(engine.awaitText("第二句。第三句。"));
        assertEquals(TtsAudioDelivery.PLAYBACK, engine.invocations.get(0).delivery());
        assertEquals(TtsAudioDelivery.PREPARED_PLAYBACK, engine.invocations.get(1).delivery());
        assertEquals(0L, audioBridge.firstFinishedAt(), "follow-up synthesis must not wait for playback completion");
        runtime.stopAll("test done");
    }

    @Test
    void streamingSessionKeepsVoiceControlsFromItsFirstPacket() throws Exception {
        PipelineEngine engine = new PipelineEngine(true);
        SlowAudioBridge audioBridge = new SlowAudioBridge();
        TtsRuntime runtime = new TtsRuntime(new FakeGameEnvironment(), executorManager, engine, audioBridge, ignored -> {}, ignored -> {});
        prepareRuntime(runtime);
        TtsSpeechSessionKey key = TtsSpeechSessionKey.of("module.dubhe", 63L, 1, "controls-context");
        TtsVoiceProfile firstVoice = new TtsVoiceProfile(
                "Meilin", 1.0F, 0, "", null, 1, "", Map.of("happy", 0.75F), ZonosVoiceMode.TEXT_ONLY);
        TtsVoiceProfile laterVoice = new TtsVoiceProfile(
                "Meilin", 1.0F, 0, "", null, 1, "", Map.of("sad", 0.5F), ZonosVoiceMode.TEXT_ONLY);

        runtime.submitSpeech(key, TtsTextInputMode.SENTENCE_STREAM, false,
                requestWithVoice("controls-first", "第一句。", firstVoice));
        assertTrue(engine.awaitText("第一句。"), "the first sentence should reach synthesis");
        runtime.submitSpeech(key, TtsTextInputMode.SENTENCE_STREAM, false,
                requestWithVoice("controls-next", "第二句。", laterVoice));
        runtime.submitSpeech(key, TtsTextInputMode.SENTENCE_STREAM, true,
                requestWithVoice("controls-end", "第三句。", laterVoice));
        engine.releaseFirstSynthesis();

        assertTrue(engine.awaitText("第二句。第三句。"), "the remaining sentences should reach synthesis");
        List<Map<String, Float>> appliedControls;
        synchronized (engine.invocations) {
            appliedControls = engine.invocations.stream().map(Invocation::controls).toList();
        }
        assertEquals(List.of(firstVoice.controls(), firstVoice.controls()), appliedControls);
        runtime.stopAll("test done");
    }

    @Test
    void aChineseOnlyModelNeverReceivesLatinLetters() throws Exception {
        PipelineEngine engine = new PipelineEngine();
        engine.actAsModelWithScripts(List.of("HAN"));
        SlowAudioBridge audioBridge = new SlowAudioBridge();
        TtsRuntime runtime = new TtsRuntime(new FakeGameEnvironment(), executorManager, engine, audioBridge, ignored -> {}, ignored -> {});
        prepareRuntime(runtime);

        runtime.submit(request("zh-only-1", "你好 world 今天 hello 吗"), null, null);

        assertTrue(engine.awaitInvocations(1), "the request should reach the engine");
        assertEquals("你好 今天 吗", engine.textOf("zh-only-1"),
                "a Chinese-only model has no phonemes for English letters; keeping them is what it reads as noise");
        runtime.stopAll("test done");
    }

    @Test
    void aModelThatDeclaresEnglishKeepsContractionsAndPunctuation() throws Exception {
        PipelineEngine engine = new PipelineEngine();
        engine.actAsModelWithScripts(List.of("HAN", "LATIN"));
        SlowAudioBridge audioBridge = new SlowAudioBridge();
        TtsRuntime runtime = new TtsRuntime(new FakeGameEnvironment(), executorManager, engine, audioBridge, ignored -> {}, ignored -> {});
        prepareRuntime(runtime);
        String sentence = "Whenever you're ready, let's begin.";

        runtime.submit(request("zh-en-1", sentence), null, null);

        assertTrue(engine.awaitInvocations(1), "the request should reach the engine");
        assertEquals(sentence, engine.textOf("zh-en-1"),
                "a model that declares English should receive its contractions and punctuation unchanged");
        runtime.stopAll("test done");
    }

    @Test
    void textTheModelCannotSayIsReportedAsSuchAndNeverSynthesized() throws Exception {
        PipelineEngine engine = new PipelineEngine();
        engine.actAsModelWithScripts(List.of("HAN"));
        SlowAudioBridge audioBridge = new SlowAudioBridge();
        TtsRuntime runtime = new TtsRuntime(new FakeGameEnvironment(), executorManager, engine, audioBridge, ignored -> {}, ignored -> {});
        prepareRuntime(runtime);
        java.util.concurrent.atomic.AtomicReference<TtsFailure> failure =
                new java.util.concurrent.atomic.AtomicReference<>();

        TtsOperationResult result = runtime.synthesize(
                request("zh-only-english", "Hello there, how are you?"),
                5_000L,
                ignored -> {},
                () -> {},
                () -> {},
                failure::set);

        assertFalse(result.accepted(), "English on a Chinese-only model must not turn into noise");
        assertEquals(TtsFailureCode.TEXT_SCRIPT_UNSUPPORTED, failure.get().code(),
                "the reason is the model's script coverage, not an empty request");
        assertEquals("TTS_SYNTHESIS_TEXT_SCRIPT_UNSUPPORTED", failure.get().message());
        assertEquals(0, engine.invocations.size(), "the model must not be asked to say what it cannot");
        runtime.stopAll("test done");
    }

    @Test
    void aStreamOfEnglishIsReportedOnceWhenItsEndPacketArrives() throws Exception {
        PipelineEngine engine = new PipelineEngine();
        engine.actAsModelWithScripts(List.of("HAN"));
        SlowAudioBridge audioBridge = new SlowAudioBridge();
        List<com.rheinmetal.tianshu.api.diagnostics.DiagnosticEvent> diagnostics =
                new java.util.concurrent.CopyOnWriteArrayList<>();
        TtsRuntime runtime = new TtsRuntime(recordingEnvironment(diagnostics),
                executorManager, engine, audioBridge, ignored -> {}, ignored -> {});
        prepareRuntime(runtime);
        TtsSpeechSessionKey key = TtsSpeechSessionKey.of("module.dubhe", 71L, 1, "context");

        runtime.submitSpeech(key, TtsTextInputMode.SENTENCE_STREAM, false, request("stream-1", "Hello there."));
        runtime.submitSpeech(key, TtsTextInputMode.SENTENCE_STREAM, false, request("stream-2", "How are you?"));
        assertTrue(scriptFiltered(diagnostics).isEmpty(),
                "a stream cannot be judged until it ends; no per-packet report");

        runtime.submitSpeech(key, TtsTextInputMode.SENTENCE_STREAM, true, request("stream-3", "Fine, thanks."));

        assertEquals(0, engine.invocations.size(), "nothing in the stream was sayable");
        List<com.rheinmetal.tianshu.api.diagnostics.DiagnosticEvent> reports = scriptFiltered(diagnostics);
        assertEquals(1, reports.size(), "the whole stream reports once, when it ends");
        assertEquals("29", reports.getFirst().attributes().get("removedLatin"),
                "the count is the stream's, not the last packet's");
        runtime.stopAll("test done");
    }

    @Test
    void aStreamThatSaidSomethingDoesNotReportTheEnglishFeet() throws Exception {
        PipelineEngine engine = new PipelineEngine();
        engine.actAsModelWithScripts(List.of("HAN"));
        SlowAudioBridge audioBridge = new SlowAudioBridge();
        List<com.rheinmetal.tianshu.api.diagnostics.DiagnosticEvent> diagnostics =
                new java.util.concurrent.CopyOnWriteArrayList<>();
        TtsRuntime runtime = new TtsRuntime(recordingEnvironment(diagnostics),
                executorManager, engine, audioBridge, ignored -> {}, ignored -> {});
        prepareRuntime(runtime);
        TtsSpeechSessionKey key = TtsSpeechSessionKey.of("module.dubhe", 72L, 1, "context");

        runtime.submitSpeech(key, TtsTextInputMode.SENTENCE_STREAM, false, request("mixed-1", "你好。"));
        runtime.submitSpeech(key, TtsTextInputMode.SENTENCE_STREAM, true, request("mixed-2", "Bye."));

        assertTrue(engine.awaitInvocations(1), "the Chinese sentence must still be spoken");
        assertTrue(scriptFiltered(diagnostics).isEmpty(),
                "a stream that produced speech is not a silent stream, even if its tail was dropped");
        runtime.stopAll("test done");
    }

    private static List<com.rheinmetal.tianshu.api.diagnostics.DiagnosticEvent> scriptFiltered(
            List<com.rheinmetal.tianshu.api.diagnostics.DiagnosticEvent> diagnostics) {
        return diagnostics.stream().filter(event -> "TTS_TEXT_SCRIPT_FILTERED".equals(event.code())).toList();
    }

    private static IGameEnvironment recordingEnvironment(
            List<com.rheinmetal.tianshu.api.diagnostics.DiagnosticEvent> diagnostics) {
        FakeGameEnvironment delegate = new FakeGameEnvironment();
        return new IGameEnvironment() {
            @Override public void executeOnMainThread(Runnable task) { delegate.executeOnMainThread(task); }
            @Override public Path getGameDirectory() { return delegate.getGameDirectory(); }
            @Override public boolean isClientSide() { return delegate.isClientSide(); }
            @Override public void openFolder(Path dir) { delegate.openFolder(dir); }
            @Override public void info(String msg) { delegate.info(msg); }
            @Override public void warn(String msg) { delegate.warn(msg); }
            @Override public void error(String msg, Throwable failure) { delegate.error(msg, failure); }
            @Override public com.rheinmetal.tianshu.api.diagnostics.DiagnosticSink diagnostics() {
                return diagnostics::add;
            }
        };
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

    private static TtsRequest request(String requestId, String text) {
        return new TtsRequest(requestId, groupId(requestId), requestId, requestId, text, TtsRequestSource.of("module.dubhe"), TtsPlaybackPolicy.QUEUE, Priority.NORMAL, TtsVoiceProfile.defaults());
    }

    private static TtsRequest requestWithVoice(String requestId, String text, TtsVoiceProfile voiceProfile) {
        return new TtsRequest(requestId, groupId(requestId), requestId, requestId, text,
                TtsRequestSource.of("module.dubhe"), TtsPlaybackPolicy.QUEUE, Priority.NORMAL, voiceProfile);
    }

    private static TtsRequest interruptRequest(String requestId, String text) {
        return new TtsRequest(requestId, requestId, requestId, requestId, text, TtsRequestSource.SYSTEM, TtsPlaybackPolicy.CANCEL_SENTENCE_AND_PLAY, Priority.HIGH, TtsVoiceProfile.defaults());
    }

    private static String groupId(String requestId) {
        return requestId.startsWith("long") || requestId.startsWith("short") ? "chat-session" : requestId;
    }

    private static final class PipelineEngine implements TtsSynthesisEngine {
        private final List<Invocation> invocations = java.util.Collections.synchronizedList(new ArrayList<>());
        private final boolean blockFirstSynthesis;
        private final CountDownLatch releaseFirstSynthesis = new CountDownLatch(1);
        /** Catalog script declarations of the model this fake pretends to run; null means "not loaded". */
        private volatile List<String> supportedScripts;

        private PipelineEngine() {
            this(false);
        }

        private PipelineEngine(boolean blockFirstSynthesis) {
            this.blockFirstSynthesis = blockFirstSynthesis;
        }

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
            return true;
        }

        @Override
        public int sampleRate() {
            return 24_000;
        }

        @Override
        public TtsBackendSnapshot backendSnapshot() {
            return new TtsBackendSnapshot(true, true, TtsBackendType.MOSS, "moss", true, sampleRate(), ".", System.currentTimeMillis());
        }

        @Override
        public boolean useModel(String modelName) {
            return true;
        }

        void actAsModelWithScripts(List<String> scripts) {
            this.supportedScripts = List.copyOf(scripts);
        }

        @Override
        public java.util.Optional<com.rheinmetal.tianshu.echo.synthesis.TtsBackendSelection> activeSelection() {
            List<String> current = supportedScripts;
            if (current == null) {
                return java.util.Optional.empty();
            }
            com.rheinmetal.tianshu.echo.model.TtsModelInfo info = new com.rheinmetal.tianshu.echo.model.TtsModelInfo();
            info.name = "lab.model." + String.join("_", current);
            info.supportedScripts = current;
            return java.util.Optional.of(new com.rheinmetal.tianshu.echo.synthesis.LocalTtsBackendSelection(
                    new com.rheinmetal.tianshu.echo.synthesis.TtsResolvedModel(Path.of("."), info, TtsBackendType.POCKET)));
        }

        String textOf(String requestId) {
            synchronized (invocations) {
                return invocations.stream()
                        .filter(invocation -> invocation.requestId().equals(requestId))
                        .map(Invocation::text)
                        .findFirst()
                        .orElse("");
            }
        }

        @Override
        public int contextualSentenceLimit(List<String> sentences) {
            return 2;
        }

        @Override
        public void synthesize(TtsRequest request, com.rheinmetal.tianshu.echo.synthesis.TtsAudioSink sink) {
            TtsSynthesisMode mode = sink.preferredSynthesisMode();
            invocations.add(new Invocation(request.requestId(), request.text(), mode, sink.delivery(),
                    request.voiceProfile().controls(), System.currentTimeMillis()));
            if (blockFirstSynthesis && invocations.size() == 1) {
                try {
                    releaseFirstSynthesis.await(2L, TimeUnit.SECONDS);
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                }
            }
            int audioMillis = request.requestId().startsWith("long") || request.requestId().equals("interrupt-1") ? 1_600 : 300;
            byte[] audio = new byte[24_000 * 2 * audioMillis / 1000];
            audio[0] = marker(request.requestId());
            sink.accept(audio);
            sink.reportSynthesisMetrics(new com.rheinmetal.tianshu.echo.synthesis.TtsSynthesisMetrics(
                    mode,
                    request.text().length(),
                    audioMillis,
                    mode == TtsSynthesisMode.STREAMING ? 900L : 120L,
                    mode == TtsSynthesisMode.STREAMING ? 220L : 120L
            ));
        }

        private byte marker(String requestId) {
            if (requestId.startsWith("long")) {
                return 1;
            }
            if (requestId.equals("interrupt-2")) {
                return 8;
            }
            if (requestId.startsWith("interrupt")) {
                return 9;
            }
            return 2;
        }

        @Override
        public void interrupt() {
        }

        @Override
        public void shutdown() {
        }

        boolean awaitInvocations(int expected) throws InterruptedException {
            long deadline = System.currentTimeMillis() + 2_000L;
            while (System.currentTimeMillis() < deadline) {
                synchronized (invocations) {
                    if (invocations.size() >= expected) {
                        return true;
                    }
                }
                Thread.sleep(10L);
            }
            synchronized (invocations) {
                return invocations.size() >= expected;
            }
        }

        long startedAt(String requestId) {
            synchronized (invocations) {
                return invocations.stream()
                        .filter(invocation -> invocation.requestId().equals(requestId))
                        .mapToLong(Invocation::startedAtMillis)
                        .findFirst()
                        .orElse(0L);
            }
        }

        TtsSynthesisMode modeOf(String requestId) {
            synchronized (invocations) {
                return invocations.stream()
                        .filter(invocation -> invocation.requestId().equals(requestId))
                        .map(Invocation::mode)
                        .findFirst()
                        .orElse(TtsSynthesisMode.FULL);
            }
        }

        boolean awaitText(String text) throws InterruptedException {
            long deadline = System.currentTimeMillis() + 2_000L;
            while (System.currentTimeMillis() < deadline) {
                synchronized (invocations) {
                    if (invocations.stream().anyMatch(invocation -> invocation.text().equals(text))) {
                        return true;
                    }
                }
                Thread.sleep(10L);
            }
            synchronized (invocations) {
                return invocations.stream().anyMatch(invocation -> invocation.text().equals(text));
            }
        }

        void releaseFirstSynthesis() {
            releaseFirstSynthesis.countDown();
        }
    }

    private record Invocation(String requestId, String text, TtsSynthesisMode mode, TtsAudioDelivery delivery,
                              Map<String, Float> controls, long startedAtMillis) {
    }

    private static final class SlowAudioBridge implements IAudioBridge {
        private final CountDownLatch firstFinish = new CountDownLatch(1);
        private final List<Integer> playedMarkers = java.util.Collections.synchronizedList(new ArrayList<>());
        private volatile Runnable callback;
        private volatile long firstFinishedAt;

        @Override public void ensureHardwareRunning() {}
        @Override public void releaseCaptureHardware() {}
        @Override public void startRecording() {}
        @Override public byte[] stopRecording() { return new byte[0]; }
        @Override public void startStreamRecording(java.util.function.Consumer<byte[]> onAudioChunk) {}
        @Override public void stopStreamRecording() {}
        @Override public void startTtsPlayback(int sampleRate) {}
        @Override public void feedTtsAudio(byte[] audio) {
            if (audio != null && audio.length > 0) {
                playedMarkers.add((int) audio[0]);
            }
            try {
                Thread.sleep(audio.length > 20_000 ? 450L : 80L);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        }
        @Override public void finishTtsPlayback() {
            if (firstFinishedAt == 0L) {
                firstFinishedAt = System.currentTimeMillis();
                firstFinish.countDown();
            }
            Runnable current = callback;
            callback = null;
            if (current != null) {
                current.run();
            }
        }
        @Override public void setOnPlaybackFinished(Runnable callback) { this.callback = callback; }
        @Override public void stopTtsPlayback() { callback = null; }
        @Override public void playAudio(byte[] audioData, int sampleRate) {}
        @Override public void stopPlayback() {}
        @Override public boolean isRecording() { return false; }
        @Override public boolean isPlaying() { return false; }
        @Override public boolean isStreaming() { return false; }
        @Override public List<String> getAvailableMicNames() { return List.of(); }
        @Override public String getCurrentMicName() { return ""; }
        @Override public void selectMic(String micName) {}
        @Override public void switchToNextMic() {}
        @Override public void shutdown() {}

        boolean awaitFirstFinish() throws InterruptedException {
            return firstFinish.await(2L, TimeUnit.SECONDS);
        }

        long firstFinishedAt() {
            return firstFinishedAt;
        }

        boolean awaitFeedCount(int expected) throws InterruptedException {
            long deadline = System.currentTimeMillis() + 2_000L;
            while (System.currentTimeMillis() < deadline) {
                synchronized (playedMarkers) {
                    if (playedMarkers.size() >= expected) {
                        return true;
                    }
                }
                Thread.sleep(10L);
            }
            synchronized (playedMarkers) {
                return playedMarkers.size() >= expected;
            }
        }

        List<Integer> playedMarkers() {
            synchronized (playedMarkers) {
                return List.copyOf(playedMarkers);
            }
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
