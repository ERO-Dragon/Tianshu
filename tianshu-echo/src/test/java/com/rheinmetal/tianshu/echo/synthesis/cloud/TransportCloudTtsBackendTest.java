package com.rheinmetal.tianshu.echo.synthesis.cloud;

import com.rheinmetal.tianshu.echo.runtime.TtsFailureCode;
import com.rheinmetal.tianshu.echo.runtime.TtsFailureException;
import com.rheinmetal.tianshu.echo.runtime.TtsRequest;
import com.rheinmetal.tianshu.echo.runtime.TtsVoiceProfile;
import com.rheinmetal.tianshu.echo.synthesis.TtsAudioSink;
import com.rheinmetal.tianshu.protocol.Priority;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The cloud backend's contract: encoded chunks in, decoded PCM out, and a failure that keeps the provider's
 * reason instead of collapsing into "synthesis failed".
 */
class TransportCloudTtsBackendTest {

    private static final TtsCloudProfile PROFILE =
            new TtsCloudProfile("edge", "wss://example.invalid/v1", "zh-CN-XiaoxiaoNeural", 1_000L);

    @Test
    void aTruncatedUtteranceCannotChangeTheNextUtterancesPcm() throws Exception {
        byte[] mp3;
        try (var fixture = getClass().getResourceAsStream("/cloud/edge-sample.mp3")) {
            mp3 = java.util.Objects.requireNonNull(fixture).readAllBytes();
        }
        List<byte[]> chunks = new ArrayList<>();
        chunks.add(java.util.Arrays.copyOf(mp3, mp3.length / 2));
        var backend = new TransportCloudTtsBackend(new FakeTransport(chunks), new JLayerMp3Decoder());
        backend.initialize(PROFILE);
        backend.synthesize(request("first"), ignored -> {});

        chunks.set(0, mp3);
        var actual = new java.io.ByteArrayOutputStream();
        backend.synthesize(request("next"), actual::writeBytes);
        var expected = new java.io.ByteArrayOutputStream();
        new JLayerMp3Decoder().decode(mp3, expected::writeBytes);
        assertArrayEquals(expected.toByteArray(), actual.toByteArray());
    }

    @Test
    void decodedChunksReachTheSinkInOrder() {
        FakeTransport transport = new FakeTransport(List.of(new byte[]{1}, new byte[]{2}, new byte[]{3}));
        List<byte[]> pcm = new ArrayList<>();
        TransportCloudTtsBackend backend = new TransportCloudTtsBackend(transport, new DoublingDecoder());

        assertTrue(backend.initialize(PROFILE));
        backend.synthesize(request("hello"), pcm::add);

        assertEquals(3, pcm.size());
        assertArrayEquals(new byte[]{1, 1}, pcm.get(0));
        assertArrayEquals(new byte[]{3, 3}, pcm.get(2));
        assertEquals("hello", transport.spokenText);
        assertEquals(PROFILE, transport.spokenProfile);
    }

    @Test
    void aProviderFailureKeepsItsCode() {
        FakeTransport transport = new FakeTransport(List.of());
        transport.failure = new TtsFailureException(TtsFailureCode.CLOUD_RATE_LIMITED, "429");
        TransportCloudTtsBackend backend = new TransportCloudTtsBackend(transport, new DoublingDecoder());
        backend.initialize(PROFILE);

        TtsFailureException thrown = assertThrows(TtsFailureException.class,
                () -> backend.synthesize(request("hello"), chunk -> { }));

        assertEquals(TtsFailureCode.CLOUD_RATE_LIMITED, thrown.code());
    }

    @Test
    void undecodableAudioIsReportedAsAProviderResponseProblem() {
        FakeTransport transport = new FakeTransport(List.of(new byte[]{9}));
        Mp3Decoder brokenDecoder = (encoded, pcmSink) -> {
            throw new IllegalStateException("not mp3");
        };
        TransportCloudTtsBackend backend = new TransportCloudTtsBackend(transport, brokenDecoder);
        backend.initialize(PROFILE);

        TtsFailureException thrown = assertThrows(TtsFailureException.class,
                () -> backend.synthesize(request("hello"), chunk -> { }));

        assertEquals(TtsFailureCode.CLOUD_INVALID_RESPONSE, thrown.code());
    }

    @Test
    void aSinkFailureIsNotMisreportedAsAnInvalidProviderResponse() {
        FakeTransport transport = new FakeTransport(List.of(new byte[]{1}));
        TransportCloudTtsBackend backend = new TransportCloudTtsBackend(transport, new DoublingDecoder());
        backend.initialize(PROFILE);
        TtsFailureException sinkFailure = new TtsFailureException(TtsFailureCode.PLAYBACK_FAILED, "sink failed");

        TtsFailureException thrown = assertThrows(TtsFailureException.class,
                () -> backend.synthesize(request("hello"), chunk -> { throw sinkFailure; }));

        assertEquals(TtsFailureCode.PLAYBACK_FAILED, thrown.code());
    }

    @Test
    void anUtteranceWithNoEncodedAudioIsReportedAsAnInvalidResponse() {
        FakeTransport transport = new FakeTransport(List.of());
        TransportCloudTtsBackend backend = new TransportCloudTtsBackend(transport, new DoublingDecoder());
        backend.initialize(PROFILE);

        TtsFailureException thrown = assertThrows(TtsFailureException.class,
                () -> backend.synthesize(request("hello"), ignored -> { }));

        assertEquals(TtsFailureCode.CLOUD_INVALID_RESPONSE, thrown.code());
    }

    @Test
    void anAlreadyCancelledSinkDoesNotStartACloudRequest() {
        FakeTransport transport = new FakeTransport(List.of(new byte[]{1}));
        TransportCloudTtsBackend backend = new TransportCloudTtsBackend(transport, new DoublingDecoder());
        backend.initialize(PROFILE);
        TtsAudioSink sink = new TtsAudioSink() {
            @Override
            public void accept(byte[] audio) {
                throw new AssertionError("cancelled audio must never reach the sink");
            }

            @Override
            public boolean isCancellationRequested() {
                return true;
            }
        };

        backend.synthesize(request("hello"), sink);

        assertEquals(0, transport.speakCalls);
    }

    @Test
    void cancellationFromTheSinkStopsFurtherEncodedChunks() {
        FakeTransport transport = new FakeTransport(List.of(new byte[]{1}, new byte[]{2}));
        TransportCloudTtsBackend backend = new TransportCloudTtsBackend(transport, new DoublingDecoder());
        backend.initialize(PROFILE);
        AtomicBoolean cancelled = new AtomicBoolean();
        List<byte[]> pcm = new ArrayList<>();
        TtsAudioSink sink = new TtsAudioSink() {
            @Override
            public void accept(byte[] audio) {
                pcm.add(audio);
                cancelled.set(true);
            }

            @Override
            public boolean isCancellationRequested() {
                return cancelled.get();
            }
        };

        backend.synthesize(request("hello"), sink);

        assertEquals(1, pcm.size());
    }

    @Test
    void encodedAudioThatProducesNoPcmIsReportedAsAnInvalidResponse() {
        FakeTransport transport = new FakeTransport(List.of(new byte[]{1}));
        Mp3Decoder silentDecoder = (encoded, pcmSink) -> { };
        TransportCloudTtsBackend backend = new TransportCloudTtsBackend(transport, silentDecoder);
        backend.initialize(PROFILE);

        TtsFailureException thrown = assertThrows(TtsFailureException.class,
                () -> backend.synthesize(request("hello"), ignored -> { }));

        assertEquals(TtsFailureCode.CLOUD_INVALID_RESPONSE, thrown.code());
    }

    @Test
    void interruptStopsTheTransportAndDropsLaterAudio() {
        FakeTransport transport = new FakeTransport(List.of(new byte[]{1}, new byte[]{2}));
        List<byte[]> pcm = new ArrayList<>();
        TransportCloudTtsBackend backend = new TransportCloudTtsBackend(transport, new DoublingDecoder());
        backend.initialize(PROFILE);
        transport.beforeChunk = () -> backend.interrupt();

        backend.synthesize(request("hello"), pcm::add);

        assertTrue(transport.cancelled, "interrupt has to reach the provider, not only the sink");
        assertTrue(pcm.isEmpty(), "audio arriving after the interrupt must not be played");
    }

    @Test
    void interruptWithoutAnActiveRequestDoesNotCancelTheNextRequest() {
        FakeTransport transport = new FakeTransport(List.of(new byte[]{7}));
        TransportCloudTtsBackend backend = new TransportCloudTtsBackend(transport, new DoublingDecoder());
        backend.initialize(PROFILE);

        backend.interrupt();
        List<byte[]> pcm = new ArrayList<>();
        backend.synthesize(request("hello"), pcm::add);

        assertEquals(0, transport.cancelCalls);
        assertEquals(1, pcm.size());
        assertArrayEquals(new byte[]{7, 7}, pcm.get(0));
    }

    @Test
    void aTransportFailureAfterInterruptDoesNotTurnCancellationIntoAnError() {
        FakeTransport transport = new FakeTransport(List.of(new byte[]{1}));
        transport.failureAfterChunk = new IllegalStateException("socket closed");
        TransportCloudTtsBackend backend = new TransportCloudTtsBackend(transport, new DoublingDecoder());
        backend.initialize(PROFILE);
        transport.beforeChunk = backend::interrupt;

        backend.synthesize(request("hello"), ignored -> { });

        assertTrue(transport.cancelled);
    }

    @Test
    void shutdownClosesTheTransportAndMarksTheBackendUninitialized() {
        FakeTransport transport = new FakeTransport(List.of());
        TransportCloudTtsBackend backend = new TransportCloudTtsBackend(transport, new DoublingDecoder());
        backend.initialize(PROFILE);

        backend.shutdown();

        assertTrue(transport.closed);
        assertFalse(backend.isInitialized());
    }

    @Test
    void aBackendWithoutAProfileRefusesToInitialize() {
        TransportCloudTtsBackend backend = new TransportCloudTtsBackend(new FakeTransport(List.of()),
                new DoublingDecoder());

        assertFalse(backend.initialize(null));
        assertFalse(backend.initialize(new TtsCloudProfile("", "", "", 0L)));
        assertFalse(backend.isInitialized());
    }

    @Test
    void speakingBeforeInitializeFailsInsteadOfOpeningASocket() {
        FakeTransport transport = new FakeTransport(List.of(new byte[]{1}));
        TransportCloudTtsBackend backend = new TransportCloudTtsBackend(transport, new DoublingDecoder());

        TtsFailureException thrown = assertThrows(TtsFailureException.class,
                () -> backend.synthesize(request("hello"), chunk -> { }));

        assertEquals(TtsFailureCode.SYNTHESIS_ENGINE_UNAVAILABLE, thrown.code());
        assertEquals(0, transport.speakCalls);
    }

    @Test
    void emptyTextFailsBeforeTheProviderIsCharged() {
        FakeTransport transport = new FakeTransport(List.of());
        TransportCloudTtsBackend backend = new TransportCloudTtsBackend(transport, new DoublingDecoder());
        backend.initialize(PROFILE);

        TtsFailureException thrown = assertThrows(TtsFailureException.class,
                () -> backend.synthesize(request("   "), chunk -> { }));

        assertEquals(TtsFailureCode.EMPTY_TEXT, thrown.code());
        assertEquals(0, transport.speakCalls);
    }

    @Test
    void theCloudBackendSpeaksAtTheFormatTheEndpointServes() {
        TransportCloudTtsBackend backend = new TransportCloudTtsBackend(new FakeTransport(List.of()),
                new DoublingDecoder());

        assertEquals(24_000, backend.sampleRate());
        assertEquals(1, backend.contextualSentenceLimit(List.of("一", "二")));
    }

    private static TtsRequest request(String text) {
        return new TtsRequest("req", "grp", "env", "trace", text, null, null, Priority.NORMAL,
                TtsVoiceProfile.defaults());
    }

    private static final class DoublingDecoder implements Mp3Decoder {
        @Override
        public void decode(byte[] encoded, Consumer<byte[]> pcmSink) {
            byte value = encoded.length == 0 ? 0 : encoded[0];
            pcmSink.accept(new byte[]{value, value});
        }
    }

    private static final class FakeTransport implements CloudTtsTransport {
        private final List<byte[]> chunks;
        private final List<byte[]> emitted = new ArrayList<>();
        private TtsCloudProfile spokenProfile;
        private String spokenText;
        private int speakCalls;
        private volatile boolean cancelled;
        private boolean closed;
        private int cancelCalls;
        private TtsFailureException failure;
        private RuntimeException failureAfterChunk;
        private Runnable beforeChunk;

        private FakeTransport(List<byte[]> chunks) {
            this.chunks = chunks;
        }

        @Override
        public void speak(
                TtsCloudProfile profile,
                String text,
                Consumer<byte[]> onEncodedAudio,
                BooleanSupplier cancellationRequested
        ) {
            speakCalls++;
            spokenProfile = profile;
            spokenText = text;
            if (cancelled || cancellationRequested.getAsBoolean()) {
                return;
            }
            if (failure != null) {
                throw failure;
            }
            for (byte[] chunk : chunks) {
                if (cancelled || cancellationRequested.getAsBoolean()) {
                    return;
                }
                if (beforeChunk != null) {
                    beforeChunk.run();
                }
                emitted.add(chunk);
                if (!cancelled && !cancellationRequested.getAsBoolean()) {
                    onEncodedAudio.accept(chunk);
                }
                if (failureAfterChunk != null) {
                    throw failureAfterChunk;
                }
            }
        }

        @Override
        public void cancel() {
            cancelCalls++;
            cancelled = true;
        }

        @Override
        public void close() {
            closed = true;
        }
    }
}
