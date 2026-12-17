package com.rheinmetal.tianshu.echo.synthesis;

import com.rheinmetal.tianshu.echo.runtime.TtsRequest;
import com.rheinmetal.tianshu.echo.synthesis.cloud.TtsCloudProfile;
import com.rheinmetal.tianshu.testkit.FakeGameEnvironment;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The load/swap contract of {@link TtsEngineProvider}: a candidate that never becomes current is always
 * released, and the backend that is serving is only closed once its replacement has been adopted.
 */
class TtsEngineProviderTest {

    @Test
    void initializeErrorReleasesTheCandidateAndLeavesTheRunningBackendServing() {
        RecordingBackend running = new RecordingBackend(TtsBackendType.SHERPA, true);
        RecordingBackend candidate = new RecordingBackend(TtsBackendType.MOSS, true);
        OutOfMemoryError fatal = new OutOfMemoryError("synthetic initialize failure");
        candidate.failWith(fatal);
        TtsEngineProvider provider = providerUsing(running, candidate);

        assertSame(running, provider.acquire(selection("model-a", TtsBackendType.SHERPA), false).backend());

        Error thrown = assertThrows(Error.class,
                () -> provider.acquire(selection("model-b", TtsBackendType.MOSS), false));

        assertSame(fatal, thrown, "the fatal from initialize has to reach the caller unchanged");
        assertEquals(1, candidate.shutdowns, "the candidate that never became current must be released once");
        assertEquals(0, running.shutdowns, "a failed switch must not touch the backend that is serving");
        assertSame(running, provider.acquire(selection("model-a", TtsBackendType.SHERPA), false).backend(),
                "the previous backend must still be the one in charge");
    }

    @Test
    void rejectedInitializeKeepsThePreviousBackendAndReleasesTheCandidate() {
        RecordingBackend running = new RecordingBackend(TtsBackendType.SHERPA, true);
        RecordingBackend candidate = new RecordingBackend(TtsBackendType.MOSS, false);
        TtsEngineProvider provider = providerUsing(running, candidate);

        provider.acquire(selection("model-a", TtsBackendType.SHERPA), false);
        TtsEngineProvider.Load failed = provider.acquire(selection("model-b", TtsBackendType.MOSS), false);

        assertEquals(TtsEngineProvider.Outcome.FAILED, failed.outcome());
        assertSame(running, failed.backend());
        assertEquals(1, candidate.shutdowns, "a candidate that reported failure must be released once");
        assertEquals(0, running.shutdowns);
    }

    @Test
    void successfulSwitchClosesThePreviousBackendExactlyOnce() {
        RecordingBackend first = new RecordingBackend(TtsBackendType.SHERPA, true);
        RecordingBackend second = new RecordingBackend(TtsBackendType.MOSS, true);
        TtsEngineProvider provider = providerUsing(first, second);

        assertEquals(TtsEngineProvider.Outcome.RELOADED,
                provider.acquire(selection("model-a", TtsBackendType.SHERPA), false).outcome());
        assertEquals(TtsEngineProvider.Outcome.RELOADED,
                provider.acquire(selection("model-b", TtsBackendType.MOSS), false).outcome());

        assertEquals(1, first.shutdowns, "the replaced backend must be closed");
        assertEquals(0, second.shutdowns, "the adopted backend must stay open");

        TtsEngineProvider.Load again = provider.acquire(selection("model-b", TtsBackendType.MOSS), false);
        assertEquals(TtsEngineProvider.Outcome.UNCHANGED, again.outcome());
        assertSame(second, again.backend());
        assertEquals(1, first.shutdowns, "an unchanged acquire must not close anything");
        assertEquals(0, second.shutdowns);
    }

    @Test
    void successfulSwitchKeepsTheNewBackendActiveWhenRetiringThePreviousOneFails() {
        RecordingBackend first = new RecordingBackend(TtsBackendType.SHERPA, true);
        first.failShutdownWith(new IllegalStateException("synthetic release failure"));
        RecordingBackend second = new RecordingBackend(TtsBackendType.MOSS, true);
        TtsEngineProvider provider = providerUsing(first, second);
        TtsBackendSelection target = selection("model-b", TtsBackendType.MOSS);

        TtsEngineProvider.Load switched = provider.acquire(selection("model-a", TtsBackendType.SHERPA), false);
        assertSame(first, switched.backend());

        TtsEngineProvider.Load load = provider.acquire(target, false);

        assertEquals(TtsEngineProvider.Outcome.RELOADED, load.outcome());
        assertSame(second, load.backend());
        assertTrue(second.isInitialized());
        assertSame(second, provider.acquire(target, false).backend());
    }

    @Test
    void failedShutdownDetachesTheBackendBeforePropagatingTheReleaseFailure() {
        RecordingBackend first = new RecordingBackend(TtsBackendType.SHERPA, true);
        first.failShutdownWith(new IllegalStateException("synthetic release failure"));
        RecordingBackend second = new RecordingBackend(TtsBackendType.MOSS, true);
        TtsEngineProvider provider = providerUsing(first, second);
        TtsBackendSelection firstSelection = selection("model-a", TtsBackendType.SHERPA);
        TtsBackendSelection secondSelection = selection("model-b", TtsBackendType.MOSS);

        provider.acquire(firstSelection, false);

        assertThrows(IllegalStateException.class, provider::shutdown);
        TtsEngineProvider.Load reloaded = provider.acquire(secondSelection, false);

        assertEquals(TtsEngineProvider.Outcome.RELOADED, reloaded.outcome());
        assertSame(second, reloaded.backend());
    }

    /**
     * Reloading the model that is already running must not keep a second copy of it resident.
     *
     * <p>Its "fallback" would be another copy of the very files being reloaded, so overlapping the two buys
     * nothing but a doubled peak — which is what this check pins down by requiring the release to happen
     * before the replacement is even constructed.</p>
     */
    @Test
    void reloadingTheRunningModelReleasesItBeforeTheReplacementIsBuilt() {
        List<String> events = new java.util.ArrayList<>();
        RecordingBackend first = new RecordingBackend(TtsBackendType.SHERPA, true, events, "first");
        RecordingBackend second = new RecordingBackend(TtsBackendType.SHERPA, true, events, "second");
        TtsEngineProvider provider = providerUsing(first, second);
        TtsBackendSelection target = selection("model-a", TtsBackendType.SHERPA);

        provider.acquire(target, false);
        assertEquals(List.of("init:first"), List.copyOf(events));

        assertEquals(TtsEngineProvider.Outcome.RELOADED, provider.acquire(target, true).outcome());

        assertEquals(List.of("init:first", "shutdown:first", "init:second"), List.copyOf(events),
                "the running copy has to be closed before the replacement starts loading");
        assertEquals(1, first.shutdowns);
        assertEquals(0, second.shutdowns);
    }

    @Test
    void aCloudSelectionLoadsThroughTheSameTransactionalPath() {
        CloudRecordingBackend cloud = new CloudRecordingBackend();
        TtsEngineProvider provider = providerUsing(cloud);
        CloudTtsBackendSelection first = new CloudTtsBackendSelection(
                new TtsCloudProfile("edge", "", "zh-CN-XiaoxiaoNeural", 1_000L));

        TtsEngineProvider.Load load = provider.acquire(first, false);

        assertEquals(TtsEngineProvider.Outcome.RELOADED, load.outcome());
        assertSame(cloud, load.backend());
        assertEquals("edge", cloud.initializedProvider);

        TtsEngineProvider.Load again = provider.acquire(first, false);
        assertEquals(TtsEngineProvider.Outcome.UNCHANGED, again.outcome(),
                "the same profile must not rebuild the backend");
        assertEquals(1, cloud.initializations, "a cloud backend is initialized once per distinct selection");
    }

    @Test
    void switchingToAnotherCloudVoiceReplacesTheBackend() {
        CloudRecordingBackend first = new CloudRecordingBackend();
        CloudRecordingBackend second = new CloudRecordingBackend();
        TtsEngineProvider provider = providerUsing(first, second);
        CloudTtsBackendSelection a = new CloudTtsBackendSelection(
                new TtsCloudProfile("edge", "", "zh-CN-XiaoxiaoNeural", 1_000L));
        CloudTtsBackendSelection b = new CloudTtsBackendSelection(
                new TtsCloudProfile("edge", "", "zh-CN-YunxiNeural", 1_000L));

        provider.acquire(a, false);
        TtsEngineProvider.Load switched = provider.acquire(b, false);

        assertEquals(TtsEngineProvider.Outcome.RELOADED, switched.outcome());
        assertEquals(1, first.shutdowns, "the voice that is no longer selected has to be closed");
        assertEquals("zh-CN-YunxiNeural", second.initializedVoice);
    }

    private static final class CloudRecordingBackend implements com.rheinmetal.tianshu.echo.synthesis.cloud.CloudTtsBackend {
        private boolean initialized;
        private String initializedProvider;
        private String initializedVoice;
        private int initializations;
        int shutdowns;

        @Override
        public boolean initialize(com.rheinmetal.tianshu.echo.synthesis.cloud.TtsCloudProfile profile) {
            initialized = true;
            initializations++;
            initializedProvider = profile.providerId();
            initializedVoice = profile.voiceId();
            return true;
        }

        @Override
        public boolean isInitialized() {
            return initialized;
        }

        @Override
        public int sampleRate() {
            return 24_000;
        }

        @Override
        public void synthesize(TtsRequest request, TtsAudioSink sink) {
            throw new UnsupportedOperationException("cloud backend cannot synthesize in a unit test");
        }

        @Override
        public void interrupt() {
        }

        @Override
        public void shutdown() {
            initialized = false;
            shutdowns++;
        }
    }
    private static TtsEngineProvider providerUsing(TtsBackend... backends) {
        Deque<TtsBackend> queue = new ArrayDeque<>(List.of(backends));
        return new TtsEngineProvider(new FakeGameEnvironment(), null, backendType -> queue.removeFirst());
    }

    private static TtsBackendSelection selection(String directory, TtsBackendType backendType) {
        return new LocalTtsBackendSelection(model(directory, backendType));
    }

    private static TtsResolvedModel model(String directory, TtsBackendType backendType) {
        return new TtsResolvedModel(Path.of(directory), null, backendType);
    }

    private static final class RecordingBackend implements LocalTtsBackend {
        private final TtsBackendType backendType;
        private final boolean initializes;
        private final List<String> events;
        private final String name;
        private boolean initialized;
        private Error initializationError;
        private RuntimeException shutdownFailure;
        int shutdowns;

        private RecordingBackend(TtsBackendType backendType, boolean initializes) {
            this(backendType, initializes, new java.util.ArrayList<>(), backendType.name());
        }

        private RecordingBackend(TtsBackendType backendType, boolean initializes, List<String> events, String name) {
            this.backendType = backendType;
            this.initializes = initializes;
            this.events = events;
            this.name = name;
        }

        private void failWith(Error error) {
            this.initializationError = error;
        }

        private void failShutdownWith(RuntimeException failure) {
            this.shutdownFailure = failure;
        }

        @Override
        public boolean initialize(TtsResolvedModel model) {
            events.add("init:" + name);
            if (initializationError != null) {
                throw initializationError;
            }
            initialized = initializes;
            return initializes;
        }

        @Override
        public boolean isInitialized() {
            return initialized;
        }

        @Override
        public int sampleRate() {
            return 24_000;
        }

        @Override
        public void synthesize(TtsRequest request, TtsAudioSink sink) {
            throw new UnsupportedOperationException(backendType + " cannot synthesize in a unit test");
        }

        @Override
        public void interrupt() {
        }

        @Override
        public void shutdown() {
            events.add("shutdown:" + name);
            shutdowns++;
            initialized = false;
            if (shutdownFailure != null) {
                throw shutdownFailure;
            }
        }
    }
}
