package com.rheinmetal.tianshu.echo.playback;

import com.rheinmetal.tianshu.testkit.FakeGameEnvironment;
import com.rheinmetal.tianshu.api.IAudioBridge;
import com.rheinmetal.tianshu.testkit.TestLlmSupport;
import com.rheinmetal.tianshu.echo.runtime.TtsRequest;
import com.rheinmetal.tianshu.echo.runtime.TtsRequestSource;
import com.rheinmetal.tianshu.echo.runtime.TtsSession;
import com.rheinmetal.tianshu.echo.runtime.TtsPlaybackPolicy;
import com.rheinmetal.tianshu.echo.runtime.TtsVoiceProfile;
import com.rheinmetal.tianshu.protocol.Priority;
import com.rheinmetal.tianshu.protocol.runtime.ProtocolExecutorManager;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;

class TtsPlaybackControllerTest {
    @Test
    void rejectedPumpReleasesTheSlotAndReportsFailure() {
        var executor = new ProtocolExecutorManager(Runnable::run);
        executor.close();
        var result = new AtomicReference<IAudioBridge.PlaybackOutcome>();
        var controller = new TtsPlaybackController(new RecordingAudioBridge(), new FakeGameEnvironment(),
                (session, outcome) -> result.set(outcome), executor);
        var session = session("rejected", TtsRequestSource.SYSTEM);
        controller.enqueue(session);
        controller.begin(session, 1_000);
        assertEquals(IAudioBridge.PlaybackOutcome.FAILED, result.get());
        assertFalse(controller.isBusy());
    }

    @Test
    void stopAllDispatchesAudioBridgeStopOffCallerThread() throws Exception {
        ProtocolExecutorManager executors = new ProtocolExecutorManager(Runnable::run);
        RecordingAudioBridge audioBridge = new RecordingAudioBridge();
        TtsPlaybackController controller = new TtsPlaybackController(
                audioBridge,
                new FakeGameEnvironment(),
                (session, outcome) -> { },
                executors
        );
        String callerThread = Thread.currentThread().getName();

        try {
            controller.stopAll("test stop");

            assertTrue(audioBridge.stopCalled.await(2, TimeUnit.SECONDS));
            assertNotEquals(callerThread, audioBridge.stopThread.get());
        } finally {
            executors.close();
        }
    }

    @Test
    void previewWaitsForPcmPrebufferBeforeStarting() throws Exception {
        ProtocolExecutorManager executors = new ProtocolExecutorManager(Runnable::run);
        RecordingAudioBridge audioBridge = new RecordingAudioBridge();
        TtsPlaybackController controller = new TtsPlaybackController(
                audioBridge,
                new FakeGameEnvironment(),
                (session, outcome) -> { },
                executors
        );
        TtsSession session = session("preview", TtsRequestSource.PREVIEW);
        try {
            controller.enqueue(session);
            controller.begin(session, 1_000);
            assertTrue(controller.feed(session, new byte[100]));
            assertEquals(0, audioBridge.startCount);
            assertTrue(controller.feed(session, new byte[1_180]));
            assertTrue(audioBridge.startCalled.await(1, TimeUnit.SECONDS));
            assertEquals(1, audioBridge.startCount);
        } finally {
            executors.close();
        }
    }

    @Test
    void previewFinishStartsShortStreamAndDrainsAudio() throws Exception {
        ProtocolExecutorManager executors = new ProtocolExecutorManager(Runnable::run);
        RecordingAudioBridge audioBridge = new RecordingAudioBridge();
        TtsPlaybackController controller = new TtsPlaybackController(
                audioBridge,
                new FakeGameEnvironment(),
                (session, outcome) -> { },
                executors
        );
        TtsSession session = session("short-preview", TtsRequestSource.PREVIEW);
        try {
            controller.enqueue(session);
            controller.begin(session, 1_000);
            assertTrue(controller.feed(session, new byte[20]));
            controller.finish(session);
            assertTrue(audioBridge.finishCalled.await(1, TimeUnit.SECONDS));
            assertEquals(1, audioBridge.startCount);
            assertEquals(1, audioBridge.feedCount);
            assertEquals(1, audioBridge.finishCount);
        } finally {
            executors.close();
        }
    }

    @Test
    void previewStreamsAnOversizedSentenceAfterAShortPrefixWithoutLosingSamples() throws Exception {
        try (var executors = new ProtocolExecutorManager(Runnable::run)) {
            var bridge = new RecordingAudioBridge();
            var controller = new TtsPlaybackController(bridge, new FakeGameEnvironment(), (session, outcome) -> {}, executors);
            var session = session("sentence", TtsRequestSource.PREVIEW);
            var expected = new byte[6400];
            new Random(1L).nextBytes(expected);
            controller.enqueue(session);
            controller.begin(session, 1000);
            assertTrue(controller.feed(session, java.util.Arrays.copyOf(expected, 40)));
            assertTrue(controller.feed(session, java.util.Arrays.copyOfRange(expected, 40, expected.length)));
            controller.finish(session);
            assertTrue(bridge.finishCalled.await(2, TimeUnit.SECONDS));
            assertArrayEquals(expected, bridge.received.toByteArray());
        }
    }

    @Test
    void emptyPreviewFailsWithoutStartingTheDevice() {
        try (var executors = new ProtocolExecutorManager(Runnable::run)) {
            var bridge = new RecordingAudioBridge();
            var result = new AtomicReference<IAudioBridge.PlaybackOutcome>();
            var controller = new TtsPlaybackController(bridge, new FakeGameEnvironment(), (session, outcome) -> result.set(outcome), executors);
            var session = session("empty", TtsRequestSource.PREVIEW);
            controller.enqueue(session);
            controller.begin(session, 24000);
            controller.finish(session);
            assertEquals(IAudioBridge.PlaybackOutcome.FAILED, result.get());
            assertEquals(0, bridge.startCount);
        }
    }

    @Test
    void normalSpeechStillStartsAtBegin() throws Exception {
        ProtocolExecutorManager executors = new ProtocolExecutorManager(Runnable::run);
        RecordingAudioBridge audioBridge = new RecordingAudioBridge();
        TtsPlaybackController controller = new TtsPlaybackController(
                audioBridge,
                new FakeGameEnvironment(),
                (session, outcome) -> { },
                executors
        );
        TtsSession session = session("normal", TtsRequestSource.SYSTEM);
        try {
            controller.enqueue(session);
            controller.begin(session, 1_000);
            assertTrue(audioBridge.startCalled.await(1, TimeUnit.SECONDS));
            assertEquals(1, audioBridge.startCount);
        } finally {
            executors.close();
        }
    }

    private static TtsSession session(String requestId, TtsRequestSource source) {
        return new TtsSession(new TtsRequest(
                requestId, requestId, requestId, requestId, "test", source,
                TtsPlaybackPolicy.QUEUE, Priority.NORMAL, TtsVoiceProfile.defaults()
        ));
    }

    private static final class RecordingAudioBridge implements IAudioBridge {
        private final CountDownLatch stopCalled = new CountDownLatch(1);
        private final AtomicReference<String> stopThread = new AtomicReference<>();
        private final CountDownLatch startCalled = new CountDownLatch(1);
        private final CountDownLatch finishCalled = new CountDownLatch(1);
        private final ByteArrayOutputStream received = new ByteArrayOutputStream();
        private int startCount;
        private int feedCount;
        private int finishCount;

        @Override public void ensureHardwareRunning() { }
        @Override public void releaseCaptureHardware() { }
        @Override public void startRecording() { }
        @Override public byte[] stopRecording() { return new byte[0]; }
        @Override public void startStreamRecording(Consumer<byte[]> onAudioChunk) { }
        @Override public void stopStreamRecording() { }
        @Override public void startTtsPlayback(int sampleRate) { startCount++; startCalled.countDown(); }
        @Override public void feedTtsAudio(byte[] audio) { received.writeBytes(audio); feedCount++; }
        @Override public void finishTtsPlayback() { finishCount++; finishCalled.countDown(); }
        @Override public void setOnPlaybackFinished(Runnable callback) { }

        @Override
        public void stopTtsPlayback() {
            stopThread.set(Thread.currentThread().getName());
            stopCalled.countDown();
        }

        @Override public void playAudio(byte[] audioData, int sampleRate) { }
        @Override public void stopPlayback() { }
        @Override public boolean isRecording() { return false; }
        @Override public boolean isPlaying() { return false; }
        @Override public boolean isStreaming() { return false; }
        @Override public List<String> getAvailableMicNames() { return List.of(); }
        @Override public String getCurrentMicName() { return ""; }
        @Override public void selectMic(String micName) { }
        @Override public void switchToNextMic() { }
        @Override public void shutdown() { }
    }
}
