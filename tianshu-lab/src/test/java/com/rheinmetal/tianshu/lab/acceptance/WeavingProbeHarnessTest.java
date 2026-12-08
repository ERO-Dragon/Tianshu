package com.rheinmetal.tianshu.lab.acceptance;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.rheinmetal.tianshu.core.lifecycle.module.ModuleRegistrationContext;
import com.rheinmetal.tianshu.core.lifecycle.module.ModuleRuntimeContext;
import com.rheinmetal.tianshu.core.lifecycle.module.ModuleServiceRegistry;
import com.rheinmetal.tianshu.core.runtime.ModuleRuntimeState;
import com.rheinmetal.tianshu.lab.bridge.weaving.LabWeavingProbe;
import com.rheinmetal.tianshu.protocol.runtime.ProtocolRuntime;
import com.rheinmetal.tianshu.protocol.trigger.TriggerRegistry;
import com.rheinmetal.tianshu.testkit.FakeGameEnvironment;
import com.rheinmetal.tianshu.weaving.LlmModule;
import com.rheinmetal.tianshu.weaving.LlmModuleService;
import com.rheinmetal.tianshu.weaving.runtime.LlmRuntimeState;
import com.rheinmetal.tianshu.weaving.settings.WeavingConfiguration;
import com.rheinmetal.tianshu.weaving.settings.LlmReasoningProfile;
import com.rheinmetal.tianshu.weaving.settings.LlmReasoningWire;
import com.rheinmetal.tianshu.weaving.contract.LLMPromptRequestPayload;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Boots the real weaving module against a real endpoint and lets the in-game probe drive it.
 *
 * <p>This is the probe's own self-check. The in-game run is the evidence; a probe that never ran
 * anywhere is not a measurement, and a wiring mistake would only surface as forty red rows in a
 * client somebody has to sit in front of. The harness is deliberately small: a throwaway directory, a
 * local endpoint that answers like an OpenAI-compatible provider, and the real module started through
 * its real host phases.</p>
 */
final class WeavingProbeHarnessTest {

    private FakeProviderEndpoint endpoint;
    private FakeGameEnvironment environment;
    private ProtocolRuntime runtime;
    private LlmModule module;
    private ModuleServiceRegistry services;
    private LabWeavingProbe probe;

    @BeforeEach
    void start() throws Exception {
        endpoint = new FakeProviderEndpoint();
        Path root = Files.createTempDirectory("lab-weaving-probe");
        runtime = new ProtocolRuntime(Runnable::run);
        services = new ModuleServiceRegistry();
        ModuleRuntimeState state = new ModuleRuntimeState();
        environment = new FakeGameEnvironment();
        module = new LlmModule(environment, new ProbeConfig(root, endpoint.baseUrl()), runtime);
        module.register(new ModuleRegistrationContext(runtime, services));
        module.prepare(new ModuleRuntimeContext(runtime, services, new TriggerRegistry(), state));
        module.start(null);
        probe = new LabWeavingProbe(runtime, services, root);
        WeavingAcceptanceCases.bind(probe);
        LlmModuleService moduleService = services.require(LlmModuleService.class);
        long deadline = System.currentTimeMillis() + 15_000L;
        while (moduleService.snapshot().state() != LlmRuntimeState.RUNNING
                && System.currentTimeMillis() < deadline) {
            Thread.sleep(20L);
        }
        assertEquals(LlmRuntimeState.RUNNING, moduleService.snapshot().state(),
                () -> "the cloud lane did not start: " + moduleService.snapshot().failureMessage());
    }

    @AfterEach
    void stop() {
        WeavingAcceptanceCases.bind(null);
        if (module != null) {
            module.destroy();
        }
        if (runtime != null) {
            runtime.close();
        }
        if (endpoint != null) {
            endpoint.close();
        }
    }

    @Test
    void onePromptReachesTheProbeThroughTheRuntime() throws Exception {
        LLMPromptRequestPayload payload = new LLMPromptRequestPayload("dbg.1",
                List.of(LLMPromptRequestPayload.MessageItemPayload.user("hi")),
                List.of(), null, false, false, 8, null,
                LLMPromptRequestPayload.SamplingPayload.empty());
        LabWeavingProbe.Call call = probe.advancedPrompt(payload, 8_000L);
        String status = String.valueOf(probe.status(5_000L));
        assertEquals(1, call.responses().size(), () -> "no response; capabilities="
                + probe.capabilitiesInstalled()
                + " endpointHits=" + endpoint.requests.get()
                + " status=" + status
                + " dead=" + runtime.deadLetters().snapshot(20)
                + " warnings=" + environment.warnings
                + " errors=" + environment.errors);
    }

    @Test
    void theProbeDrivesTheModuleThroughThePublicProtocol() {
        List<String> failed = new ArrayList<>();
        List<String> results = new ArrayList<>();
        for (String id : List.of("W-ENV-01", "W-ENV-02", "W-REQ-01", "W-REQ-02", "W-RAG-01",
                "W-RAG-08", "W-PRI-01", "W-PRI-05", "W-PRI-06", "W-SVC-01", "W-SVC-02", "W-SVC-08", "W-LIFE-01")) {
            AcceptanceOutcome outcome = AcceptanceRunner.standard().runOne(id);
            results.add(id + "=" + outcome.status() + " (" + outcome.detail() + ")");
            if (outcome.status() == AcceptanceOutcome.Status.FAIL) {
                failed.add(id + ": " + outcome.detail());
            }
            assertFalse(outcome.status() == AcceptanceOutcome.Status.SKIP && outcome.detail().contains("not installed"),
                    () -> id + " skipped as if weaving were absent: " + outcome.detail());
        }
        assertTrue(failed.isEmpty(), () -> "probe cases failed: " + failed);
        assertEquals(13, results.size());
    }

    @Test
    void managedSessionSurvivesCloseAndReportsBothTurns() {
        var session = AcceptanceRunner.standard().runOne("W-SES-01");
        assertEquals(AcceptanceOutcome.Status.PASS, session.status(), session::detail);
        assertEquals(2, endpoint.requests.get());
    }

    @Test
    void bothSessionModesReplayTheSameToolAndThinkingOnTheWire() {
        var outcome = AcceptanceRunner.standard().runOne("W-SES-02");
        assertEquals(AcceptanceOutcome.Status.PASS, outcome.status(), outcome::detail);
        assertEquals(4, endpoint.bodies.size());
        for (int first : List.of(0, 2)) {
            var tools = endpoint.bodies.get(first).getAsJsonArray("tools");
            assertEquals(1, tools.size());
            var next = endpoint.bodies.get(first + 1);
            assertEquals(tools, next.get("tools"));
            var messages = next.getAsJsonArray("messages");
            var assistant = messages.get(messages.size() - 2).getAsJsonObject();
            assertEquals("probe reasoning", assistant.get("reasoning_content").getAsString());
            assertEquals("call_probe", assistant.getAsJsonArray("tool_calls").get(0).getAsJsonObject().get("id").getAsString());
            assertEquals("call_probe", messages.get(messages.size() - 1).getAsJsonObject().get("tool_call_id").getAsString());
        }
    }

    @Test
    void sessionValidationAndArchiveQueriesDoNotGenerate() {
        var validation = AcceptanceRunner.standard().runOne("W-SES-04");
        assertEquals(AcceptanceOutcome.Status.PASS, validation.status(), validation::detail);
        assertEquals(0, endpoint.requests.get());
        var journal = AcceptanceRunner.standard().runOne("W-SES-05");
        assertEquals(AcceptanceOutcome.Status.PASS, journal.status(), journal::detail);
        assertEquals(2, endpoint.requests.get());
    }

    @Test
    void theCancellationAndDiscardedStatePathsTerminate() {
        AcceptanceOutcome cancel = AcceptanceRunner.standard().runOne("W-REQ-10");
        assertFalse(cancel.status() == AcceptanceOutcome.Status.FAIL, cancel::detail);
        AcceptanceOutcome empty = AcceptanceRunner.standard().runOne("W-RAG-13");
        assertFalse(empty.status() == AcceptanceOutcome.Status.FAIL, empty::detail);
    }

    /** A minimal OpenAI-compatible provider: one blocking answer and one streaming answer. */
    private static final class FakeProviderEndpoint implements AutoCloseable {

        private final List<JsonObject> bodies = new java.util.concurrent.CopyOnWriteArrayList<>();
        private final HttpServer server;
        final java.util.concurrent.atomic.AtomicInteger requests = new java.util.concurrent.atomic.AtomicInteger();

        FakeProviderEndpoint() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/v1/models", exchange -> {
                respond(exchange, 200, "application/json",
                        "{\"data\":[{\"id\":\"probe-model\",\"object\":\"model\"}]}");
            });
            server.createContext("/v1/chat/completions", this::chat);
            server.start();
        }

        String baseUrl() {
            return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
        }

        private void chat(HttpExchange exchange) throws IOException {
            requests.incrementAndGet();
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            JsonObject request = JsonParser.parseString(body).getAsJsonObject();
            bodies.add(request);
            boolean stream = request.has("stream") && request.get("stream").getAsBoolean();
            // A long-generation request is served slowly on purpose, so the cancellation cases have a
            // window in which the answer is still being produced.
            boolean slow = request.has("max_tokens") && request.get("max_tokens").getAsInt() >= 200;
            if (stream) {
                exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, 0);
                try (OutputStream out = exchange.getResponseBody()) {
                    if (request.has("tool_choice") && "required".equals(request.get("tool_choice").getAsString())) {
                        writeFrame(out, "{\"choices\":[{\"delta\":{\"reasoning_content\":\"probe reasoning\"}}]}");
                        writeFrame(out, "{\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_probe\","
                                + "\"type\":\"function\",\"function\":{\"name\":\"lab_probe_tool\",\"arguments\":\"{}\"}}]},"
                                + "\"finish_reason\":\"tool_calls\"}]}");
                        out.write("data: [DONE]\n\n".getBytes(StandardCharsets.UTF_8));
                        return;
                    }
                    writeFrame(out, "{\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":\"你\"}}]}");
                    if (slow) {
                        Thread.sleep(3_000L);
                    }
                    writeFrame(out, "{\"choices\":[{\"index\":0,\"delta\":{\"content\":\"好\"}}]}");
                    writeFrame(out, "{\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}],"
                            + "\"usage\":{\"prompt_tokens\":7,\"completion_tokens\":2,\"total_tokens\":9}}");
                    out.write("data: [DONE]\n\n".getBytes(StandardCharsets.UTF_8));
                    out.flush();
                } catch (IOException | InterruptedException clientWentAway) {
                    if (clientWentAway instanceof InterruptedException) {
                        Thread.currentThread().interrupt();
                    }
                    // The probe cancelled; the socket closing under the handler is the expected shape.
                }
                return;
            }
            if (slow) {
                try {
                    Thread.sleep(3_000L);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
            respond(exchange, 200, "application/json",
                    "{\"id\":\"probe\",\"object\":\"chat.completion\",\"choices\":[{\"index\":0,"
                            + "\"message\":{\"role\":\"assistant\",\"content\":\"你好，这是验收回答\"},"
                            + "\"finish_reason\":\"stop\"}],\"usage\":{\"prompt_tokens\":7,"
                            + "\"completion_tokens\":9,\"total_tokens\":16}}");
        }

        private static void writeFrame(OutputStream out, String payload) throws IOException {
            out.write(("data: " + payload + "\n\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
        }

        private static void respond(HttpExchange exchange, int status, String type, String body) throws IOException {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", type);
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }

    /** The configuration the probe needs: one endpoint, one model, one throwaway directory. */
    private static final class ProbeConfig implements WeavingConfiguration {

        private final Path root;
        private final String baseUrl;

        ProbeConfig(Path root, String baseUrl) {
            this.root = root;
            this.baseUrl = baseUrl;
        }

        @Override
        public boolean isLlmEnabled() {
            return true;
        }

        @Override
        public String getCustomLlmName() {
            return "probe";
        }

        @Override
        public Path getLlmBasePath() {
            return root.resolve("llm");
        }

        @Override
        public String getLlmRemoteBaseUrl() {
            return baseUrl;
        }

        @Override
        public String getLlmRemoteApiKey() {
            return "sk-probe";
        }

        @Override
        public LlmReasoningProfile getLlmReasoningProfile() {
            return new LlmReasoningProfile(LlmReasoningWire.DEEPSEEK_THINKING, true, List.of("high"), 1);
        }

        @Override
        public String getLlmProviderId() {
            return "custom";
        }

        @Override
        public String getLlmRemoteModel() {
            return "probe-model";
        }

        @Override
        public int getLlmContextWindowTokens() {
            return 32_000;
        }

        @Override
        public int getLlmRequestTimeoutSeconds() {
            return 10;
        }

        @Override
        public long getLlmAutoLoadDelayMillis() {
            return 0L;
        }
    }
}