package com.rheinmetal.tianshu.echo.voice;

import com.rheinmetal.tianshu.echo.voice.TtsVoiceRecorder.Result.Status;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.TargetDataLine;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class TtsVoiceRecorderTest {
    @TempDir
    Path directory;

    @Test
    void reachingTheModelLimitClosesTheDeviceAndPublishesOnePlayableWav() throws Exception {
        TestMicrophone mic = new TestMicrophone();
        TtsVoiceRecorder recorder = new TtsVoiceRecorder(Runnable::run, mic);
        var result = recorder.start(directory, 1.5).join();
        assertTrue(result.successful());
        assertEquals(1, mic.closeCount);
        assertEquals(List.of(result.file()), files());
        TtsReferenceAudio audio = new TtsReferenceAudioLoader().loadMono(result.file());
        assertEquals(16_000, audio.sampleRate());
        assertEquals(24_000, audio.samples().length);
        assertEquals(1.5, result.inspection().durationSeconds());
        assertFalse(recorder.isRecording());
    }

    @Test
    void manualStopValidatesCapturedFramesAndCancellationDiscardsThem() throws IOException {
        TestMicrophone mic = new TestMicrophone();
        TtsVoiceRecorder recorder = new TtsVoiceRecorder(Runnable::run, mic);
        mic.onRead = recorder::stop;
        var result = recorder.start(directory, 60).join();
        assertEquals(Status.SAVED, result.status());
        assertEquals(1, result.inspection().durationSeconds());
        mic.onRead = recorder::cancel;
        assertEquals(Status.CANCELLED, recorder.start(directory, 60).join().status());
        assertEquals(List.of(result.file()), files());
        assertEquals(2, mic.closeCount);
    }

    @Test
    void silentRecordingLeavesNoFiles() throws IOException {
        TestMicrophone mic = new TestMicrophone();
        mic.silent = true;
        var recorder = new TtsVoiceRecorder(Runnable::run, mic);
        var result = recorder.start(directory, 2).join();
        assertEquals(Status.REJECTED, result.status());
        assertEquals(TtsReferenceAudioCheck.Quality.SILENT, result.inspection().quality());
        assertEquals(1, mic.closeCount);
        assertTrue(files().isEmpty());
    }

    @Test
    void cancellationWhileQueuedNeverOpensHardware() {
        var pending = new AtomicReference<Runnable>();
        var recorder = new TtsVoiceRecorder(pending::set, format -> fail("cancelled before opening"));
        var result = recorder.start(directory, 60);
        assertEquals(Status.BUSY, recorder.start(directory, 60).join().status());
        recorder.close();
        assertTrue(result.isDone(), "a cancelled queued recording cannot rely on its task ever starting");
        assertFalse(recorder.isRecording());
        pending.get().run();
        assertEquals(Status.CANCELLED, result.join().status());
        assertEquals(Status.CANCELLED, recorder.start(directory, 60).join().status());
        assertFalse(recorder.isRecording());
    }

    @Test
    void aLateQueuedTaskDoesNotStartOrStopItsReplacement() {
        var pending = new AtomicReference<Runnable>();
        TestMicrophone mic = new TestMicrophone();
        var recorder = new TtsVoiceRecorder(pending::set, mic);
        var old = recorder.start(directory, 1);
        Runnable previous = pending.get();
        recorder.cancel();
        assertEquals(Status.CANCELLED, old.join().status());
        var current = recorder.start(directory, 1);
        previous.run();
        assertEquals(0, mic.closeCount);
        assertTrue(recorder.isRecording());
        pending.get().run();
        assertEquals(Status.SAVED, current.join().status());
        assertEquals(1, mic.closeCount);
    }

    @Test
    void interruptWhileFramesAreAvailableReleasesTheLineAndDiscardsAudio() throws IOException {
        TestMicrophone mic = new TestMicrophone();
        mic.onRead = Thread.currentThread()::interrupt;
        var recorder = new TtsVoiceRecorder(Runnable::run, mic);
        try {
            var result = recorder.start(directory, 60).join();
            assertEquals(Status.CANCELLED, result.status());
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        assertEquals(1, mic.closeCount);
        assertTrue(files().isEmpty());
    }

    @Test
    void acquisitionAndSchedulingFailuresReleaseTheirSlots() {
        TestMicrophone mic = new TestMicrophone();
        var recorder = new TtsVoiceRecorder(Runnable::run, mic);
        mic.openFailure = new LineUnavailableException();
        assertEquals(Status.DEVICE_UNAVAILABLE, recorder.start(directory, 2).join().status());
        mic.openFailure = new IllegalArgumentException();
        assertEquals(Status.UNSUPPORTED_CAPTURE, recorder.start(directory, 2).join().status());
        assertEquals(2, mic.closeCount);
        assertFalse(recorder.isRecording());

        var rejected = new TtsVoiceRecorder(task -> { throw new RejectedExecutionException(); }, mic);
        assertEquals(Status.FAILED, rejected.start(directory, 2).join().status());
        assertFalse(rejected.isRecording());
    }

    private List<Path> files() throws IOException {
        try (var paths = Files.list(directory)) {
            return paths.toList();
        }
    }

    /** Each read delivers one second of frames, except at a fractional duration limit. */
    private static final class TestMicrophone implements TtsVoiceRecorder.Microphone {
        int closeCount;
        boolean silent;
        Runnable onRead = () -> {};
        Exception openFailure;

        @Override
        public TargetDataLine acquire(javax.sound.sampled.AudioFormat format) {
            int available = (int) format.getFrameRate() * format.getFrameSize();
            return (TargetDataLine) Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[]{TargetDataLine.class}, (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "open" -> {
                                if (openFailure != null) throw openFailure;
                            }
                            case "start" -> {}
                            case "available" -> { return available; }
                            case "read" -> {
                                byte[] target = (byte[]) args[0];
                                int offset = (int) args[1];
                                int count = (int) args[2];
                                if (!silent) {
                                    for (int i = 0; i < count; i += 2) {
                                        target[offset + i + 1] = (byte) (32 * Math.sin(i * 0.04));
                                    }
                                }
                                onRead.run();
                                return count;
                            }
                            case "close" -> closeCount++;
                            default -> fail(method.getName());
                        }
                        return null;
                    });
        }
    }
}
