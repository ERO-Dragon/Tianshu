package com.rheinmetal.tianshu.echo.synthesis.cloud;

import com.rheinmetal.tianshu.echo.runtime.TtsFailureCode;
import com.rheinmetal.tianshu.echo.runtime.TtsFailureException;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * The JDK websocket implementation of one Edge attempt.
 *
 * <p>The JDK delivers messages on its own thread, so the listener only queues them; the transport's thread
 * consumes the queue. That keeps the socket thread free and gives every blocking wait the profile's timeout
 * instead of an unbounded hang.</p>
 */
public final class JdkEdgeTtsConnectionFactory implements EdgeTtsConnectionFactory {

    private static final String ORIGIN = "chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold";

    private static String newMuid() {
        return java.util.UUID.randomUUID().toString().replace("-", "").toUpperCase();
    }

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .build();

    @Override
    public EdgeTtsConnection open(String url, String userAgent, long timeoutMillis) {
        long budget = timeoutMillis <= 0 ? 15_000L : timeoutMillis;
        try {
            QueueingListener listener = new QueueingListener();
            CompletableFuture<WebSocket> handshake = client.newWebSocketBuilder()
                    .header("Origin", ORIGIN)
                    // The endpoint rejects a handshake without the MUID cookie the browser sends; it is a
                    // per-connection random id, not a credential.
                    .header("Cookie", "muid=" + newMuid() + ";")
                    .header("Accept-Language", "en-US,en;q=0.9")
                    .header("Pragma", "no-cache")
                    .header("Cache-Control", "no-cache")
                    .header("User-Agent", userAgent)
                    .connectTimeout(Duration.ofMillis(budget))
                    .buildAsync(URI.create(url), listener);
            return new JdkConnection(handshake, listener, budget);
        } catch (RuntimeException failure) {
            throw EdgeTtsFailures.fromThrowable(failure);
        }
    }

    static final class JdkConnection implements EdgeTtsConnection {
        private final CompletableFuture<WebSocket> socketReady = new CompletableFuture<>();
        private final QueueingListener listener;
        private final long timeoutMillis;
        private final AtomicBoolean closed = new AtomicBoolean();
        private volatile WebSocket socket;

        JdkConnection(CompletableFuture<WebSocket> handshake, QueueingListener listener, long timeoutMillis) {
            this.listener = listener;
            this.timeoutMillis = timeoutMillis;
            // Keep the buildAsync future observable. Cancelling it does not guarantee that JDK HttpClient
            // stops the handshake, and could hide a socket that completes later and needs to be aborted.
            handshake.whenComplete((connected, failure) -> {
                if (failure != null) {
                    if (!closed.get()) {
                        socketReady.completeExceptionally(failure);
                    }
                } else if (closed.get()) {
                    abort(connected);
                } else {
                    socket = connected;
                    if (closed.get()) {
                        if (socket == connected) {
                            socket = null;
                            abort(connected);
                        }
                    } else {
                        socketReady.complete(connected);
                    }
                }
            });
        }

        @Override
        public void send(String frame) {
            try {
                awaitSocket().sendText(frame, true).get(timeoutMillis, TimeUnit.MILLISECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw EdgeTtsFailures.fromThrowable(interrupted);
            } catch (ExecutionException | TimeoutException failure) {
                throw mapConnectionFailure(failure);
            }
        }

        @Override
        public void receive(Consumer<byte[]> onBinary) {
            while (true) {
                Object event;
                try {
                    event = listener.events.poll(timeoutMillis, TimeUnit.MILLISECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw EdgeTtsFailures.fromThrowable(interrupted);
                }
                if (event == null) {
                    throw new TtsFailureException(TtsFailureCode.CLOUD_TIMEOUT,
                            "Edge TTS stopped sending audio before the turn ended");
                }
                if (event instanceof byte[] audio) {
                    onBinary.accept(audio);
                    listener.requestNext();
                    continue;
                }
                if (event instanceof Throwable failure) {
                    throw mapConnectionFailure(failure);
                }
                if (!(event instanceof String text)) {
                    // Closed before turn.end: the provider ended the utterance without saying so. Treating
                    // that as success would hand the caller a truncated clip with no way to notice.
                    throw new TtsFailureException(TtsFailureCode.CLOUD_INVALID_RESPONSE,
                            "Edge TTS connection closed before the turn ended");
                }
                Optional<EdgeTtsProtocol.Frame> frame = EdgeTtsProtocol.parseTextFrame(text);
                if (frame.isPresent() && "turn.end".equals(frame.get().path())) {
                    return;
                }
                listener.requestNext();
            }
        }

        @Override
        public void close() {
            if (closed.compareAndSet(false, true)) {
                socketReady.completeExceptionally(new CancellationException("Edge TTS connection closed"));
                listener.close();
                WebSocket connected = socket;
                socket = null;
                if (connected != null) {
                    abort(connected);
                }
            }
        }

        private WebSocket awaitSocket() {
            if (closed.get()) {
                throw new CancellationException("Edge TTS connection closed");
            }
            try {
                return socketReady.get(timeoutMillis, TimeUnit.MILLISECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw EdgeTtsFailures.fromThrowable(interrupted);
            } catch (ExecutionException | TimeoutException failure) {
                throw mapConnectionFailure(failure);
            }
        }

        private static RuntimeException mapConnectionFailure(Throwable failure) {
            Throwable cause = failure;
            while ((cause instanceof ExecutionException || cause instanceof CompletionException)
                    && cause.getCause() != null) {
                cause = cause.getCause();
            }
            if (cause instanceof WebSocketHandshakeException handshake) {
                return EdgeTtsFailures.fromStatus(handshake.getResponse().statusCode());
            }
            return EdgeTtsFailures.fromThrowable(cause);
        }

        private static void abort(WebSocket socket) {
            try {
                socket.abort();
            } catch (RuntimeException ignored) {
                // Socket cleanup is best-effort and cannot replace the original transport result.
            }
        }
    }

    /** Receives JDK callbacks and hands them to the consuming thread. */
    static final class QueueingListener implements WebSocket.Listener {
        private static final Object CLOSED = new Object();
        static final int MAX_TEXT_MESSAGE_CHARS = 1024 * 1024;
        static final int MAX_BINARY_MESSAGE_BYTES = 1024 * 1024;

        private final BlockingQueue<Object> events = new ArrayBlockingQueue<>(2);
        private ByteArrayOutputStream binary = new ByteArrayOutputStream();
        private StringBuilder text = new StringBuilder();
        private volatile WebSocket socket;
        private volatile boolean closed;

        void requestNext() {
            WebSocket connected = socket;
            if (connected != null && !closed) {
                connected.request(1);
            }
        }

        synchronized void close() {
            clearPartialMessages();
            enqueueTerminal(CLOSED);
        }

        private synchronized void enqueueData(Object event) {
            if (!closed) {
                enqueue(event);
            }
        }

        private synchronized void enqueueTerminal(Object event) {
            if (!closed) {
                closed = true;
                enqueue(event);
            }
        }

        private void enqueue(Object event) {
            if (events.offer(event)) {
                return;
            }
            closed = true;
            events.clear();
            events.offer(new TtsFailureException(TtsFailureCode.CLOUD_INVALID_RESPONSE,
                    "Edge TTS produced more websocket events than the consumer could accept"));
        }

        @Override
        public void onOpen(WebSocket webSocket) {
            socket = webSocket;
            if (!closed) {
                webSocket.request(1);
            }
        }

        @Override
        public synchronized java.util.concurrent.CompletionStage<?> onText(
                WebSocket webSocket,
                CharSequence data,
                boolean last
        ) {
            if (closed) {
                return null;
            }
            if (data.length() > MAX_TEXT_MESSAGE_CHARS - text.length()) {
                rejectOversizedMessage("Edge TTS text message exceeds the configured limit");
                return null;
            }
            text.append(data);
            if (last) {
                enqueueData(text.toString());
                text = new StringBuilder();
            } else {
                webSocket.request(1);
            }
            return null;
        }

        @Override
        public synchronized java.util.concurrent.CompletionStage<?> onBinary(
                WebSocket webSocket,
                ByteBuffer data,
                boolean last
        ) {
            if (closed) {
                return null;
            }
            if (data.remaining() > MAX_BINARY_MESSAGE_BYTES - binary.size()) {
                rejectOversizedMessage("Edge TTS binary message exceeds the configured limit");
                return null;
            }
            byte[] chunk = new byte[data.remaining()];
            data.get(chunk);
            binary.writeBytes(chunk);
            if (last) {
                enqueueData(binary.toByteArray());
                binary = new ByteArrayOutputStream();
            } else {
                webSocket.request(1);
            }
            return null;
        }

        @Override
        public java.util.concurrent.CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            enqueueTerminal(CLOSED);
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            enqueueTerminal(error == null ? new IllegalStateException("Edge TTS websocket failed without a cause")
                    : error);
        }

        private synchronized void rejectOversizedMessage(String message) {
            if (closed) {
                return;
            }
            clearPartialMessages();
            closed = true;
            events.clear();
            events.offer(new TtsFailureException(TtsFailureCode.CLOUD_INVALID_RESPONSE, message));
        }

        private void clearPartialMessages() {
            binary = new ByteArrayOutputStream();
            text = new StringBuilder();
        }
    }
}
