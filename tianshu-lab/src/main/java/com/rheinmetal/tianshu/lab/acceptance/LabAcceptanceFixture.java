package com.rheinmetal.tianshu.lab.acceptance;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A controlled OpenAI-compatible upstream for the rows the real provider cannot produce.
 *
 * <p>Two shapes are needed and neither is reachable through a healthy provider: a stream that is
 * accepted and then never answered (W-REQ-12), and a source that fails once and then recovers
 * (W-LIFE-03). Both are about how weaving behaves when the far side misbehaves, so the far side has to
 * be something the bench controls.</p>
 *
 * <p>Started only when the run names a mode ({@code -PtianshuLabFixture=silent|recover}); the endpoint
 * is then {@code http://127.0.0.1:18090/v1}. It is a lab tool: no part of weaving knows it exists.</p>
 */
public final class LabAcceptanceFixture {

    /** Fixed so the settings file for a fault run can name it before the client starts. */
    public static final String BASE_URL = "http://127.0.0.1:18090/v1";
    public static final int PORT = 18090;

    private static final String PROPERTY = "tianshu.lab.acceptance.fixture";
    private static final AtomicInteger REQUESTS = new AtomicInteger();
    private static HttpServer server;

    private LabAcceptanceFixture() {
    }

    public static String mode() {
        String value = System.getProperty(PROPERTY, "");
        return value == null ? "" : value.trim().toLowerCase(java.util.Locale.ROOT);
    }

    public static synchronized void startIfRequested() {
        String requested = mode();
        if (requested.isEmpty() || server != null) {
            return;
        }
        try {
            HttpServer started = HttpServer.create(new InetSocketAddress("127.0.0.1", PORT), 0);
            started.createContext("/v1/chat/completions", LabAcceptanceFixture::chat);
            started.createContext("/v1/models", LabAcceptanceFixture::models);
            started.setExecutor(Executors.newCachedThreadPool(task -> {
                Thread thread = new Thread(task, "tianshu-lab-fixture");
                thread.setDaemon(true);
                return thread;
            }));
            started.start();
            server = started;
            System.out.println("[TianshuLab] fixture listening on " + BASE_URL + " mode=" + requested);
        } catch (IOException failed) {
            System.out.println("[TianshuLab] fixture could not start: " + failed.getMessage());
        }
    }

    public static synchronized void stop() {
        if (server != null) {
            server.stop(0);
            server = null;
            REQUESTS.set(0);
        }
    }

    private static void models(HttpExchange exchange) throws IOException {
        answer(exchange, 200, "{\"object\":\"list\",\"data\":[{\"id\":\"lab-fixture\",\"object\":\"model\"}]}");
    }

    private static void chat(HttpExchange exchange) throws IOException {
        int index = REQUESTS.incrementAndGet();
        boolean stream = readBody(exchange).contains("\"stream\":true");
        String requested = mode();
        if ("recover".equals(requested) && index == 1) {
            // The first call is the outage: the client must surface a failure, not a hang.
            answer(exchange, 503, "{\"error\":{\"message\":\"fixture outage\",\"type\":\"server_error\"}}");
            return;
        }
        if ("silent".equals(requested) && index == 1) {
            // Accept the request and answer nothing at all until the module's deadline fires.
            hold(exchange, 200_000L);
            return;
        }
        if ("sequence".equals(requested)) {
            // One process, both shapes, in the order the cases run: 1 silent, 2 normal (the recovery the
            // timeout row needs), 3 outage, 4+ normal (the recovery the lifecycle row needs).
            if (index == 1) {
                hold(exchange, 200_000L);
                return;
            }
            if (index == 3) {
                answer(exchange, 503, "{\"error\":{\"message\":\"fixture outage\",\"type\":\"server_error\"}}");
                return;
            }
        }
        if (stream) {
            streamAnswer(exchange);
        } else {
            answer(exchange, 200, "{\"id\":\"lab-fixture\",\"object\":\"chat.completion\","
                    + "\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":\"fixture-ok\"},"
                    + "\"finish_reason\":\"stop\"}],"
                    + "\"usage\":{\"prompt_tokens\":3,\"completion_tokens\":2,\"total_tokens\":5}}");
        }
    }

    private static void streamAnswer(HttpExchange exchange) throws IOException {
        exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
        exchange.sendResponseHeaders(200, 0);
        try (OutputStream out = exchange.getResponseBody()) {
            write(out, "data: {\"id\":\"lab-fixture\",\"object\":\"chat.completion.chunk\",\"choices\":"
                    + "[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":\"fixture-ok\"}}]}\n\n");
            write(out, "data: {\"id\":\"lab-fixture\",\"object\":\"chat.completion.chunk\",\"choices\":"
                    + "[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n");
            write(out, "data: [DONE]\n\n");
            out.flush();
        }
    }

    private static void hold(HttpExchange exchange, long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } finally {
            exchange.close();
        }
    }

    private static String readBody(HttpExchange exchange) {
        try (InputStream in = exchange.getRequestBody()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException unreadable) {
            return "";
        }
    }

    private static void answer(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static void write(OutputStream out, String text) throws IOException {
        out.write(text.getBytes(StandardCharsets.UTF_8));
    }
}