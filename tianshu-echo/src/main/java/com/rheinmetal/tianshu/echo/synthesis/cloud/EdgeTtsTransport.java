package com.rheinmetal.tianshu.echo.synthesis.cloud;

import com.rheinmetal.tianshu.echo.runtime.TtsFailureCode;
import com.rheinmetal.tianshu.echo.runtime.TtsFailureException;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Drives the Edge conversation: one URL, two frames out, audio frames in.
 *
 * <p>The provider-specific parts stay in two places — {@link EdgeTtsProtocol} for the text frames and
 * {@link EdgeTtsConnection} for the socket — so this class is only the ordering: config, then SSML, then
 * stream until the provider ends the turn. Cancellation closes the connection instead of ignoring its
 * output, because a provider-side request that keeps running is still billed and still occupies a slot.</p>
 */
public final class EdgeTtsTransport implements CloudTtsTransport {

    private final Supplier<EdgeTtsCredentials> credentials;
    private final EdgeTtsConnectionFactory connectionFactory;
    private final AtomicReference<Attempt> activeAttempt = new AtomicReference<>();

    public EdgeTtsTransport(Supplier<EdgeTtsCredentials> credentials,
                            EdgeTtsConnectionFactory connectionFactory) {
        this.credentials = Objects.requireNonNull(credentials, "credentials");
        this.connectionFactory = Objects.requireNonNull(connectionFactory, "connectionFactory");
    }

    @Override
    public void speak(TtsCloudProfile profile, String text, Consumer<byte[]> onEncodedAudio) {
        speak(profile, text, onEncodedAudio, () -> false);
    }

    @Override
    public void speak(
            TtsCloudProfile profile,
            String text,
            Consumer<byte[]> onEncodedAudio,
            BooleanSupplier cancellationRequested
    ) {
        Attempt attempt = new Attempt(cancellationRequested);
        if (!activeAttempt.compareAndSet(null, attempt)) {
            throw new TtsFailureException(TtsFailureCode.CLOUD_UNAVAILABLE,
                    "Edge TTS already has an active request");
        }
        try {
            if (attempt.isCancelled()) {
                return;
            }
            Resolved resolved = resolve(profile);
            if (attempt.isCancelled()) {
                return;
            }
            EdgeTtsCredentials credential = credentials.get();
            if (attempt.isCancelled()) {
                return;
            }
            String connectionId = UUID.randomUUID().toString().replace("-", "");
            String url = EdgeTtsProtocol.connectionUrl(
                    resolved.endpoint(), credential.token(), credential.version(), connectionId);
            EdgeTtsConnection connection = connectionFactory.open(
                    url, EdgeTtsProtocol.userAgent(credential.version()), profile.timeoutMillis());
            attempt.setConnection(connection);
            if (attempt.isCancelled()) {
                return;
            }
            connection.send(EdgeTtsProtocol.configFrame());
            if (attempt.isCancelled()) {
                return;
            }
            connection.send(EdgeTtsProtocol.ssmlFrame(connectionId, resolved.voice(), text));
            connection.receive(frame -> {
                if (attempt.isCancelled()) {
                    return;
                }
                byte[] audio = EdgeTtsProtocol.audioPayload(frame);
                if (audio.length > 0) {
                    onEncodedAudio.accept(audio);
                }
            });
        } catch (TtsFailureException failure) {
            if (!attempt.isCancelled()) {
                throw failure;
            }
        } catch (RuntimeException failure) {
            if (!attempt.isCancelled()) {
                throw EdgeTtsFailures.fromThrowable(failure);
            }
        } finally {
            try {
                attempt.close();
            } finally {
                activeAttempt.compareAndSet(attempt, null);
            }
        }
    }

    @Override
    public void cancel() {
        Attempt attempt = activeAttempt.get();
        if (attempt != null) {
            attempt.cancel();
        }
    }

    @Override
    public void close() {
        cancel();
    }

    /** Endpoint and voice after applying the profile's overrides to the provider's defaults. */
    private static Resolved resolve(TtsCloudProfile profile) {
        Optional<TtsCloudProviders.Provider> provider = TtsCloudProviders.byId(profile.providerId());
        String endpoint = profile.hasEndpointOverride()
                ? profile.endpoint()
                : provider.map(TtsCloudProviders.Provider::defaultEndpoint).orElse("");
        String voice = profile.hasVoiceOverride()
                ? profile.voiceId()
                : provider.map(TtsCloudProviders.Provider::defaultVoice).orElse("");
        if (endpoint.isEmpty()) {
            throw new TtsFailureException(TtsFailureCode.CLOUD_UNAVAILABLE,
                    "no endpoint is configured for cloud provider: " + profile.providerId());
        }
        if (voice.isEmpty()) {
            throw new TtsFailureException(TtsFailureCode.INVALID_REQUEST,
                    "cloud provider has no usable voice: " + profile.providerId());
        }
        return new Resolved(endpoint, voice);
    }

    private record Resolved(String endpoint, String voice) {
    }

    /** Owns all state for one speak call, including cancellation that wins while opening the connection. */
    private static final class Attempt {
        private final BooleanSupplier cancellationRequested;
        private final AtomicBoolean cancelled = new AtomicBoolean();
        private final AtomicReference<EdgeTtsConnection> connection = new AtomicReference<>();

        private Attempt(BooleanSupplier cancellationRequested) {
            this.cancellationRequested = Objects.requireNonNull(cancellationRequested, "cancellationRequested");
        }

        private boolean isCancelled() {
            return cancelled.get() || cancellationRequested.getAsBoolean();
        }

        private void setConnection(EdgeTtsConnection value) {
            if (!connection.compareAndSet(null, Objects.requireNonNull(value, "connection"))) {
                value.close();
                throw new IllegalStateException("Edge TTS connection was already assigned");
            }
            if (isCancelled()) {
                closeConnection();
            }
        }

        private void cancel() {
            cancelled.set(true);
            closeConnection();
        }

        private void close() {
            closeConnection();
        }

        private void closeConnection() {
            EdgeTtsConnection value = connection.getAndSet(null);
            if (value != null) {
                try {
                    value.close();
                } catch (RuntimeException ignored) {
                    // A failed abort cannot be recovered here and must not hide the synthesis result.
                }
            }
        }
    }
}
