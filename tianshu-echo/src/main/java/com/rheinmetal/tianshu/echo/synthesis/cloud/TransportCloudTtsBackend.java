package com.rheinmetal.tianshu.echo.synthesis.cloud;

import com.rheinmetal.tianshu.echo.runtime.TtsFailureCode;
import com.rheinmetal.tianshu.echo.runtime.TtsFailureException;
import com.rheinmetal.tianshu.echo.runtime.TtsRequest;
import com.rheinmetal.tianshu.echo.synthesis.TtsAudioSink;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/**
 * The cloud backend: transport in, PCM out.
 *
 * <p>It owns the two things the provider cannot know about: decoding (the endpoint serves MP3) and the
 * cancel contract (an interrupt has to stop the socket, not just ignore its output — otherwise the request
 * keeps running at the provider). The provider's protocol lives behind {@link CloudTtsTransport}, so the
 * failure codes it raises survive to the runtime through {@link TtsFailureException}.</p>
 */
public final class TransportCloudTtsBackend implements CloudTtsBackend {

    private final CloudTtsTransport transport;
    private final Mp3Decoder decoder;
    private final Object attemptLock = new Object();
    private SynthesisAttempt activeAttempt;
    private TtsCloudProfile profile;
    private volatile boolean initialized;

    public TransportCloudTtsBackend(CloudTtsTransport transport, Mp3Decoder decoder) {
        this.transport = Objects.requireNonNull(transport, "transport");
        this.decoder = Objects.requireNonNull(decoder, "decoder");
    }

    @Override
    public boolean initialize(TtsCloudProfile profile) {
        synchronized (attemptLock) {
            if (profile == null || profile.providerId().isEmpty()) {
                this.profile = null;
                initialized = false;
                return false;
            }
            this.profile = profile;
            initialized = true;
            return true;
        }
    }

    @Override
    public boolean isInitialized() {
        return initialized;
    }

    @Override
    public int sampleRate() {
        // The endpoint's MP3 is 24 kHz mono; the decoder emits PCM16 at the same rate, so no resampling.
        return 24_000;
    }


    @Override
    public void synthesize(TtsRequest request, TtsAudioSink sink) {
        if (sink.isCancellationRequested()) {
            return;
        }
        if (request == null || request.text() == null || request.text().isBlank()) {
            throw new TtsFailureException(TtsFailureCode.EMPTY_TEXT, "TTS cloud request text is empty");
        }
        SynthesisAttempt attempt = new SynthesisAttempt();
        TtsCloudProfile target;
        synchronized (attemptLock) {
            if (!initialized || profile == null) {
                throw new TtsFailureException(TtsFailureCode.SYNTHESIS_ENGINE_UNAVAILABLE,
                        "TTS cloud backend is not initialized");
            }
            if (activeAttempt != null) {
                throw new TtsFailureException(TtsFailureCode.SYNTHESIS_FAILED,
                        "TTS cloud backend already has an active request");
            }
            activeAttempt = attempt;
            target = profile;
        }
        BooleanSupplier cancelled = () -> attempt.cancelled.get() || sink.isCancellationRequested();
        try {
            if (cancelled.getAsBoolean()) {
                attempt.cancelled.set(true);
                return;
            }
            transport.speak(target, request.text(), encoded -> onEncoded(attempt, encoded, sink, cancelled), cancelled);
        } catch (TtsFailureException failure) {
            if (!cancelled.getAsBoolean()) {
                throw failure;
            }
        } catch (RuntimeException failure) {
            if (!cancelled.getAsBoolean()) {
                throw new TtsFailureException(TtsFailureCode.SYNTHESIS_FAILED,
                        "TTS cloud synthesis failed: " + failure.getMessage());
            }
        } finally {
            try {
                decoder.reset();
            } finally {
                synchronized (attemptLock) {
                    if (activeAttempt == attempt) {
                        activeAttempt = null;
                    }
                }
            }
        }
        if (!cancelled.getAsBoolean() && !attempt.producedPcm.get()) {
            throw new TtsFailureException(TtsFailureCode.CLOUD_INVALID_RESPONSE,
                    "TTS cloud provider returned no decodable audio");
        }
    }

    private void onEncoded(
            SynthesisAttempt attempt,
            byte[] encoded,
            TtsAudioSink sink,
            BooleanSupplier cancelled
    ) {
        if (cancelled.getAsBoolean() || encoded == null || encoded.length == 0) {
            return;
        }
        AtomicReference<RuntimeException> sinkFailure = new AtomicReference<>();
        try {
            decoder.decode(encoded, pcm -> {
                if (!cancelled.getAsBoolean() && pcm != null && pcm.length > 0) {
                    try {
                        sink.accept(pcm);
                        attempt.producedPcm.set(true);
                    } catch (RuntimeException failure) {
                        sinkFailure.compareAndSet(null, failure);
                        throw failure;
                    }
                }
            });
        } catch (TtsFailureException structured) {
            if (cancelled.getAsBoolean()) {
                return;
            }
            if (sinkFailure.get() != null) {
                throw sinkFailure.get();
            }
            throw structured;
        } catch (RuntimeException decodeFailure) {
            if (cancelled.getAsBoolean()) {
                return;
            }
            if (sinkFailure.get() != null) {
                throw sinkFailure.get();
            }
            // A decoder that cannot read a chunk means the provider's bytes are not what we agreed to speak;
            // reporting it as a synthesis failure would send the player looking for a local cause.
            throw new TtsFailureException(TtsFailureCode.CLOUD_INVALID_RESPONSE,
                    "TTS cloud audio could not be decoded: " + decodeFailure.getMessage());
        }
        if (!cancelled.getAsBoolean() && sinkFailure.get() != null) {
            throw sinkFailure.get();
        }
    }

    @Override
    public void interrupt() {
        synchronized (attemptLock) {
            if (activeAttempt == null) {
                return;
            }
            activeAttempt.cancelled.set(true);
            transport.cancel();
        }
    }

    @Override
    public void shutdown() {
        synchronized (attemptLock) {
            initialized = false;
            profile = null;
            if (activeAttempt != null) {
                activeAttempt.cancelled.set(true);
                transport.cancel();
            }
            transport.close();
        }
    }

    private static final class SynthesisAttempt {
        private final AtomicBoolean cancelled = new AtomicBoolean();
        private final AtomicBoolean producedPcm = new AtomicBoolean();
    }
}
