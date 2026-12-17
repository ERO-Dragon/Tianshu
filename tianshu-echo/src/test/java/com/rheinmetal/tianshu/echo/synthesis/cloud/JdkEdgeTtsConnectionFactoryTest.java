package com.rheinmetal.tianshu.echo.synthesis.cloud;

import com.rheinmetal.tianshu.echo.runtime.TtsFailureCode;
import com.rheinmetal.tianshu.echo.runtime.TtsFailureException;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JdkEdgeTtsConnectionFactoryTest {

    @Test
    void websocketDemandPausesAtCompleteMessageUntilTheConsumerDrainsIt() throws Exception {
        JdkEdgeTtsConnectionFactory.QueueingListener listener =
                new JdkEdgeTtsConnectionFactory.QueueingListener();
        AtomicLong demand = new AtomicLong();
        CountDownLatch nextMessageRequested = new CountDownLatch(1);
        WebSocket socket = socket(demand, new AtomicInteger(), nextMessageRequested);
        JdkEdgeTtsConnectionFactory.JdkConnection connection =
                new JdkEdgeTtsConnectionFactory.JdkConnection(
                        CompletableFuture.completedFuture(socket), listener, 1_000);
        listener.onOpen(socket);
        listener.onBinary(socket, ByteBuffer.wrap(new byte[]{1}), false);
        listener.onBinary(socket, ByteBuffer.wrap(new byte[]{2, 3}), true);
        CountDownLatch audioConsumed = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicReference<byte[]> receivedAudio = new AtomicReference<>();
        Thread receiver = new Thread(() -> {
            try {
                connection.receive(frame -> {
                    receivedAudio.set(frame);
                    audioConsumed.countDown();
                });
            } catch (Throwable thrown) {
                failure.set(thrown);
            } finally {
                finished.countDown();
            }
        });

        receiver.start();
        assertTrue(audioConsumed.await(1, TimeUnit.SECONDS));
        assertTrue(nextMessageRequested.await(1, TimeUnit.SECONDS));
        assertEquals(3, demand.get(), "the consumer requests the next callback after receiving the complete message");
        assertArrayEquals(new byte[]{1, 2, 3}, receivedAudio.get());
        listener.onText(socket, "Path:turn.end\r\n\r\n", true);
        assertTrue(finished.await(1, TimeUnit.SECONDS));
        connection.close();

        assertNull(failure.get());
    }

    @Test
    void closeWakesTheConnectionConsumer() throws Exception {
        JdkEdgeTtsConnectionFactory.QueueingListener listener =
                new JdkEdgeTtsConnectionFactory.QueueingListener();
        JdkEdgeTtsConnectionFactory.JdkConnection connection =
                new JdkEdgeTtsConnectionFactory.JdkConnection(
                        CompletableFuture.completedFuture(socket(new AtomicLong(), new AtomicInteger())),
                        listener,
                        10_000);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread receiver = new Thread(() -> {
            started.countDown();
            try {
                connection.receive(ignored -> { });
            } catch (Throwable thrown) {
                failure.set(thrown);
            } finally {
                finished.countDown();
            }
        });

        receiver.start();
        assertTrue(started.await(1, TimeUnit.SECONDS));
        awaitTimedWait(receiver);
        connection.close();

        assertTrue(finished.await(1, TimeUnit.SECONDS));
        assertTrue(failure.get() instanceof TtsFailureException);
        assertEquals(TtsFailureCode.CLOUD_INVALID_RESPONSE, ((TtsFailureException) failure.get()).code());
    }

    @Test
    void eventQueueOverflowIsReportedInsteadOfSilentlyDroppingAFrame() {
        JdkEdgeTtsConnectionFactory.QueueingListener listener =
                new JdkEdgeTtsConnectionFactory.QueueingListener();
        WebSocket socket = socket(new AtomicLong(), new AtomicInteger());
        JdkEdgeTtsConnectionFactory.JdkConnection connection =
                new JdkEdgeTtsConnectionFactory.JdkConnection(
                        CompletableFuture.completedFuture(socket), listener, 1_000);
        listener.onText(socket, "Path:metadata\r\n\r\nfirst", true);
        listener.onText(socket, "Path:metadata\r\n\r\nsecond", true);
        listener.onText(socket, "Path:metadata\r\n\r\nthird", true);

        TtsFailureException thrown = assertThrows(TtsFailureException.class,
                () -> connection.receive(ignored -> { }));

        assertEquals(TtsFailureCode.CLOUD_INVALID_RESPONSE, thrown.code());
        connection.close();
    }

    @Test
    void oversizedBinaryMessagesAreRejected() {
        JdkEdgeTtsConnectionFactory.QueueingListener listener =
                new JdkEdgeTtsConnectionFactory.QueueingListener();
        WebSocket socket = socket(new AtomicLong(), new AtomicInteger());
        JdkEdgeTtsConnectionFactory.JdkConnection connection =
                new JdkEdgeTtsConnectionFactory.JdkConnection(
                        CompletableFuture.completedFuture(socket), listener, 1_000);
        int fragmentSize = JdkEdgeTtsConnectionFactory.QueueingListener.MAX_BINARY_MESSAGE_BYTES / 2 + 1;
        listener.onBinary(socket, ByteBuffer.allocate(fragmentSize), false);
        listener.onBinary(socket, ByteBuffer.allocate(fragmentSize), true);

        TtsFailureException thrown = assertThrows(TtsFailureException.class,
                () -> connection.receive(ignored -> { }));

        assertEquals(TtsFailureCode.CLOUD_INVALID_RESPONSE, thrown.code());
        connection.close();
    }

    @Test
    void oversizedTextMessagesAreRejected() {
        JdkEdgeTtsConnectionFactory.QueueingListener listener =
                new JdkEdgeTtsConnectionFactory.QueueingListener();
        WebSocket socket = socket(new AtomicLong(), new AtomicInteger());
        JdkEdgeTtsConnectionFactory.JdkConnection connection =
                new JdkEdgeTtsConnectionFactory.JdkConnection(
                        CompletableFuture.completedFuture(socket), listener, 1_000);
        String fragment = "x".repeat(
                JdkEdgeTtsConnectionFactory.QueueingListener.MAX_TEXT_MESSAGE_CHARS / 2 + 1);
        listener.onText(socket, fragment, false);
        listener.onText(socket, fragment, true);

        TtsFailureException thrown = assertThrows(TtsFailureException.class,
                () -> connection.receive(ignored -> { }));

        assertEquals(TtsFailureCode.CLOUD_INVALID_RESPONSE, thrown.code());
        connection.close();
    }

    @Test
    void aHandshakeThatCompletesAfterTimeoutHasItsSocketAborted() {
        CompletableFuture<WebSocket> handshake = new CompletableFuture<>();
        AtomicInteger aborts = new AtomicInteger();
        WebSocket socket = socket(new AtomicLong(), aborts);
        JdkEdgeTtsConnectionFactory.QueueingListener listener =
                new JdkEdgeTtsConnectionFactory.QueueingListener();
        JdkEdgeTtsConnectionFactory.JdkConnection connection =
                new JdkEdgeTtsConnectionFactory.JdkConnection(handshake, listener, 1);

        TtsFailureException thrown = assertThrows(TtsFailureException.class, () -> connection.send("config"));
        assertEquals(TtsFailureCode.CLOUD_TIMEOUT, thrown.code());

        connection.close();
        assertFalse(handshake.isCancelled(), "the original handshake stays observable for late-socket cleanup");
        handshake.complete(socket);

        assertEquals(1, aborts.get());
    }

    @Test
    void closeWakesAThreadWaitingForTheHandshake() throws Exception {
        CompletableFuture<WebSocket> handshake = new CompletableFuture<>();
        JdkEdgeTtsConnectionFactory.JdkConnection connection =
                new JdkEdgeTtsConnectionFactory.JdkConnection(
                        handshake, new JdkEdgeTtsConnectionFactory.QueueingListener(), 10_000);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread sender = new Thread(() -> {
            started.countDown();
            try {
                connection.send("config");
            } catch (Throwable thrown) {
                failure.set(thrown);
            } finally {
                finished.countDown();
            }
        });

        sender.start();
        assertTrue(started.await(1, TimeUnit.SECONDS));
        awaitTimedWait(sender);
        connection.close();

        assertTrue(finished.await(1, TimeUnit.SECONDS));
        assertTrue(failure.get() instanceof java.util.concurrent.CancellationException);
    }

    private static WebSocket socket(AtomicLong demand, AtomicInteger aborts) {
        return socket(demand, aborts, null);
    }

    private static void awaitTimedWait(Thread thread) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
        while (thread.isAlive() && thread.getState() != Thread.State.TIMED_WAITING
                && System.nanoTime() < deadline) {
            Thread.yield();
        }
        assertEquals(Thread.State.TIMED_WAITING, thread.getState());
    }

    private static WebSocket socket(AtomicLong demand,
                                    AtomicInteger aborts,
                                    CountDownLatch demandReached) {
        return (WebSocket) Proxy.newProxyInstance(
                WebSocket.class.getClassLoader(),
                new Class<?>[]{WebSocket.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "request" -> {
                        long requested = demand.addAndGet((long) arguments[0]);
                        if (requested >= 3 && demandReached != null) {
                            demandReached.countDown();
                        }
                        yield null;
                    }
                    case "abort" -> {
                        aborts.incrementAndGet();
                        yield null;
                    }
                    case "sendText" -> CompletableFuture.completedFuture(proxy);
                    case "isOutputClosed", "isInputClosed" -> false;
                    case "toString" -> "test-websocket";
                    default -> null;
                });
    }
}
