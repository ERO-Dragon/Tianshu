package com.rheinmetal.tianshu.weaving.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.rheinmetal.tianshu.weaving.contract.LLMPromptRequestPayload;
import com.rheinmetal.tianshu.weaving.contract.LLMToolCallPayload;
import com.rheinmetal.tianshu.weaving.contract.LLMToolSpecPayload;
import com.rheinmetal.tianshu.weaving.settings.LlmBuiltinProviders;
import com.rheinmetal.tianshu.weaving.settings.LlmReasoningProfile;
import com.rheinmetal.tianshu.weaving.settings.LlmReasoningWire;
import com.rheinmetal.tianshu.weaving.settings.LlmWireCompat;
import com.rheinmetal.tianshu.weaving.settings.WeavingConfiguration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSession;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Authenticator;
import java.net.CookieHandler;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises the cloud client through a stubbed transport. No test opens a socket: the stream loop,
 * the SSE decoding, the HTTP failure reporting and the cancellation path all run against an
 * in-memory {@link InputStream}.
 */
class OpenAiCompatibleInferenceClientTest {
    private static final String BASE_URL = "https://api.deepseek.com/v1";
    /** The production default, so this fixture cannot drift away from what a fresh install sends. */
    private static final String MODEL = WeavingConfiguration.DEFAULT_LLM_REMOTE_MODEL;
    private static final Duration AWAIT = Duration.ofSeconds(5);
    private static final ExecutorService EXECUTOR = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "tianshu-llm-remote-test");
        thread.setDaemon(true);
        return thread;
    });

    @AfterAll
    static void shutDownExecutor() {
        EXECUTOR.shutdownNow();
    }

    @Test
    void aReplyCutByTheSafetyFilterFailsInsteadOfCompletingEmpty() throws Exception {
        StubHttpClient transport = stub(200,
                "data: {\"choices\":[{\"delta\":{\"content\":\"par\"},\"finish_reason\":null}]}",
                "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"content_filter\"}]}",
                "data: [DONE]");
        OpenAiCompatibleInferenceClient client = client(transport, "sk-test");

        CompletableFuture<LlmInferenceResult> streamed = client.chatStream(prompt(0), token -> { }, null, null, null);

        ExecutionException failure = assertThrows(ExecutionException.class, () -> streamed.get(5, TimeUnit.SECONDS));
        assertTrue(failure.getCause().getMessage().contains("REMOTE_LLM_CONTENT_FILTERED"),
                failure.getCause().getMessage());
    }

    @Test
    void aCompactWireShapeOmitsStreamOptionsAndRenamesTheCompletionField() {
        LLMPromptRequestPayload.SamplingPayload sampling =
                new LLMPromptRequestPayload.SamplingPayload(0.3F, 0.9F, 0.1F, -0.1F);

        String body = OpenAiCompatibleInferenceClient.buildChatRequestBody(
                MODEL,
                prompt(List.of(LlmChatMessage.user("hi")), sampling, 64, null),
                LlmReasoningProfile.NONE,
                new LlmWireCompat(false, LlmWireCompat.MaxTokensField.MAX_COMPLETION_TOKENS)
        );

        JsonObject root = JsonParser.parseString(body).getAsJsonObject();
        assertFalse(root.has("stream_options"), "a gateway that rejects stream_options must not receive it");
        assertEquals(64, root.get("max_completion_tokens").getAsInt());
        assertFalse(root.has("max_tokens"));
    }

    @Test
    void buildsOpenAiCompatibleStreamingBody() {
        LLMPromptRequestPayload.SamplingPayload sampling =
                new LLMPromptRequestPayload.SamplingPayload(0.3F, 0.9F, 0.1F, -0.1F);

        String body = OpenAiCompatibleInferenceClient.buildChatRequestBody(
                MODEL,
                prompt(List.of(LlmChatMessage.system("sys"), LlmChatMessage.user("hi"),
                        LlmChatMessage.assistant("hello")), sampling, 128, null),
                LlmReasoningProfile.NONE
        );
        JsonObject root = JsonParser.parseString(body).getAsJsonObject();

        assertEquals(MODEL, root.get("model").getAsString());
        assertTrue(root.get("stream").getAsBoolean());
        assertTrue(root.getAsJsonObject("stream_options").get("include_usage").getAsBoolean());
        assertEquals(128, root.get("max_tokens").getAsInt());
        assertEquals(0.3F, root.get("temperature").getAsFloat());
        assertEquals(0.9F, root.get("top_p").getAsFloat());
        assertEquals(0.1F, root.get("frequency_penalty").getAsFloat());
        assertEquals(-0.1F, root.get("presence_penalty").getAsFloat());

        JsonArray messages = root.getAsJsonArray("messages");
        assertEquals(3, messages.size());
        assertEquals("system", role(messages, 0));
        assertEquals("sys", content(messages, 0));
        assertEquals("user", role(messages, 1));
        assertEquals("hi", content(messages, 1));
        assertEquals("assistant", role(messages, 2));
        assertEquals("hello", content(messages, 2));
    }

    private static final LlmReasoningProfile DEEPSEEK_REASONING = new LlmReasoningProfile(
            LlmReasoningWire.DEEPSEEK_THINKING, true, List.of("low", "high", "max"), 1);
    private static final LlmReasoningProfile OPENAI_REASONING = new LlmReasoningProfile(
            LlmReasoningWire.OPENAI_EFFORT, false, List.of("low", "medium", "high"), 0);

    @Test
    void deepSeekTierZeroDisablesThinkingAndOtherTiersSendTheOfficialName() {
        JsonObject off = body(DEEPSEEK_REASONING, 0);
        assertEquals("disabled", off.getAsJsonObject("thinking").get("type").getAsString());
        assertFalse(off.has("reasoning_effort"), "the non-thinking slot has no effort name");

        JsonObject low = body(DEEPSEEK_REASONING, 1);
        assertEquals("enabled", low.getAsJsonObject("thinking").get("type").getAsString());
        assertEquals("low", low.get("reasoning_effort").getAsString());

        JsonObject max = body(DEEPSEEK_REASONING, 3);
        assertEquals("max", max.get("reasoning_effort").getAsString());

        JsonObject clamped = body(DEEPSEEK_REASONING, 99);
        assertEquals("max", clamped.get("reasoning_effort").getAsString(),
                "a stale tier clamps to the model's last level instead of failing the turn");
    }

    @Test
    void officialMiniMaxToolHistoryIsIndependentOfTheEffortWire() {
        var minimax = LlmBuiltinProviders.find("minimax");
        assertTrue(client(stub(200), "test", minimax.baseUrl()).supportsThinkingHistory());
        assertFalse(client(stub(200), "test", LlmBuiltinProviders.find("openai").baseUrl()).supportsThinkingHistory());
        assertEquals("max", body(minimax.reasoning(), null).get("reasoning_effort").getAsString());
    }

    @Test
    void openAiTierIndexSelectsTheOfficialNameWithoutANonThinkingSlot() {
        JsonObject low = body(OPENAI_REASONING, 0);
        assertEquals("low", low.get("reasoning_effort").getAsString());
        assertFalse(low.has("thinking"));

        JsonObject high = body(OPENAI_REASONING, 2);
        assertEquals("high", high.get("reasoning_effort").getAsString());
    }

    @Test
    void openAiOffTierSendsExplicitNoneWhileTheDefaultStillSendsMedium() {
        LlmReasoningProfile profile = LlmBuiltinProviders.find("openai").reasoning();
        assertTrue(profile.includesNoThinking());
        assertEquals("none", body(profile, 0).get("reasoning_effort").getAsString());
        assertEquals("low", body(profile, 1).get("reasoning_effort").getAsString());
        assertEquals("medium", body(profile, null).get("reasoning_effort").getAsString());
    }

    @Test
    void aProviderWithoutReasoningControlSendsNoField() {
        JsonObject body = body(LlmReasoningProfile.NONE, 2);

        assertFalse(body.has("thinking"));
        assertFalse(body.has("reasoning_effort"));
    }

    @Test
    void aMissingTierUsesTheModelsDefaultTierInsteadOfTheEndpointDefault() {
        JsonObject body = body(DEEPSEEK_REASONING, null);

        // DeepSeek's default tier is 1 = low, so "no override" still pins the documented default
        // rather than letting the endpoint fall back to its own (higher) default.
        assertEquals("enabled", body.getAsJsonObject("thinking").get("type").getAsString());
        assertEquals("low", body.get("reasoning_effort").getAsString());
    }

    @Test
    void aModelWithoutReasoningControlStillSendsNothingForAMissingTier() {
        JsonObject body = body(LlmReasoningProfile.NONE, null);

        assertFalse(body.has("thinking"));
        assertFalse(body.has("reasoning_effort"));
    }

    private static JsonObject body(LlmReasoningProfile profile, Integer tier) {
        return JsonParser.parseString(OpenAiCompatibleInferenceClient.buildChatRequestBody(
                MODEL, prompt(messages(), sampling(), 0, tier), profile
        )).getAsJsonObject();
    }

    // --- tool transport ---------------------------------------------------------------------------

    @Test
    void aToolCatalogueAndItsChoiceAreSentOnlyWhenTheCallerOfferedThem() {
        LlmPrompt prompt = new LlmPrompt(
                List.of(LlmChatMessage.user("place it")),
                List.of(new LLMToolSpecPayload("block.place", "place a block",
                        "{\"type\":\"object\",\"properties\":{\"x\":{\"type\":\"integer\"}}}")),
                "auto",
                sampling(),
                0,
                false,
                null
        );
        JsonObject withTools = JsonParser.parseString(
                OpenAiCompatibleInferenceClient.buildChatRequestBody(MODEL, prompt, LlmReasoningProfile.NONE)
        ).getAsJsonObject();

        JsonArray tools = withTools.getAsJsonArray("tools");
        assertEquals(1, tools.size());
        JsonObject entry = tools.get(0).getAsJsonObject();
        assertEquals("function", entry.get("type").getAsString());
        assertEquals("block.place", entry.getAsJsonObject("function").get("name").getAsString());
        assertEquals("place a block", entry.getAsJsonObject("function").get("description").getAsString());
        assertEquals("object", entry.getAsJsonObject("function").getAsJsonObject("parameters")
                .get("type").getAsString(), "the caller's schema is forwarded, not rebuilt");
        assertEquals("auto", withTools.get("tool_choice").getAsString());

        JsonObject withoutTools = body(LlmReasoningProfile.NONE, null);
        assertFalse(withoutTools.has("tools"), "a plain chat must send exactly the body it always did");
        assertFalse(withoutTools.has("tool_choice"));
    }

    @Test
    void aToolConversationReplaysCallsAndNamesTheCallEachResultAnswers() {
        LlmPrompt prompt = new LlmPrompt(
                List.of(
                        LlmChatMessage.user("place it"),
                        LlmChatMessage.assistantToolCalls("", List.of(
                                new LLMToolCallPayload("call-1", "block.place", "{\"x\":1}"))),
                        LlmChatMessage.toolResult("call-1", "placed")
                ),
                sampling(),
                0,
                false,
                null
        );
        JsonArray messages = JsonParser.parseString(
                OpenAiCompatibleInferenceClient.buildChatRequestBody(MODEL, prompt, LlmReasoningProfile.NONE)
        ).getAsJsonObject().getAsJsonArray("messages");

        JsonObject assistant = messages.get(1).getAsJsonObject();
        assertEquals("assistant", assistant.get("role").getAsString());
        JsonObject call = assistant.getAsJsonArray("tool_calls").get(0).getAsJsonObject();
        assertEquals("call-1", call.get("id").getAsString());
        assertEquals("block.place", call.getAsJsonObject("function").get("name").getAsString());
        assertEquals("{\"x\":1}", call.getAsJsonObject("function").get("arguments").getAsString());

        JsonObject result = messages.get(2).getAsJsonObject();
        assertEquals("tool", result.get("role").getAsString());
        assertEquals("call-1", result.get("tool_call_id").getAsString());
    }

    /**
     * The provider streams a call in fragments: the id and name ride the first frame and the
     * arguments arrive split. The caller gets the joined call, never the fragments.
     */
    @Test
    void aToolCallStreamedInFragmentsIsHandedOverComplete() throws Exception {
        String[] lines = {
                "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call-1\",\"type\":\"function\","
                        + "\"function\":{\"name\":\"block.place\",\"arguments\":\"\"}}]}}]}",
                "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"{\\\"x\\\":\"}}]}}]}",
                "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"1}\"}}]}}]}",
                "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"tool_calls\"}]}",
                "data: [DONE]"
        };
        OpenAiCompatibleInferenceClient client = client(stub(200, lines), "sk-test");

        LlmInferenceResult result = client.chat(prompt(64), null);

        assertEquals(1, result.toolCalls().size());
        LLMToolCallPayload call = result.toolCalls().get(0);
        assertEquals("call-1", call.id());
        assertEquals("block.place", call.name());
        assertEquals("{\"x\":1}", call.argumentsJson(), "the fragments are joined, not re-encoded");
        assertEquals("", result.text(), "a tool-only answer has no visible text");
    }

    @Test
    void twoCallsInOneAnswerKeepTheProviderOrder() throws Exception {
        String[] lines = {
                "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"c0\",\"type\":\"function\","
                        + "\"function\":{\"name\":\"first\",\"arguments\":\"{}\"}}]}}]}",
                "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":1,\"id\":\"c1\",\"type\":\"function\","
                        + "\"function\":{\"name\":\"second\",\"arguments\":\"{}\"}}]}}]}",
                "data: [DONE]"
        };
        OpenAiCompatibleInferenceClient client = client(stub(200, lines), "sk-test");

        LlmInferenceResult result = client.chat(prompt(64), null);

        assertEquals(2, result.toolCalls().size());
        assertEquals("first", result.toolCalls().get(0).name());
        assertEquals("second", result.toolCalls().get(1).name());
    }

    @Test
    void normalizesBaseUrlBeforeAppendingTheCompletionsPath() {
        assertEquals(
                BASE_URL + "/chat/completions",
                client(stub(200), "sk-test", BASE_URL).endpoint()
        );
        assertEquals(
                BASE_URL + "/chat/completions",
                client(stub(200), "sk-test", BASE_URL + "/").endpoint()
        );
        assertEquals(
                BASE_URL + "/chat/completions",
                client(stub(200), "sk-test", BASE_URL + "///").endpoint()
        );
        assertEquals(
                BASE_URL + "/chat/completions",
                client(stub(200), "sk-test", BASE_URL + "/chat/completions").endpoint()
        );
    }

    @Test
    void streamsIncrementalTokensAndSkipsUnusableFrames() throws Exception {
        StubHttpClient transport = stub(200,
                "data: {\"choices\":[{\"delta\":{\"content\":\"Hel\"}}]}",
                "",
                ": keep-alive",
                "event: message",
                "data: {broken",
                "data: {\"choices\":[{\"delta\":{\"content\":\"lo\"}}]}",
                "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":5,\"completion_tokens\":2}}",
                "data: [DONE]",
                "data: {\"choices\":[{\"delta\":{\"content\":\"after-done\"}}]}"
        );
        List<String> diagnostics = new ArrayList<>();
        OpenAiCompatibleInferenceClient client = client(transport, "sk-test", diagnostics::add);
        List<String> tokens = new ArrayList<>();

        CompletableFuture<LlmInferenceResult> streamed = client.chatStream(prompt(0), tokens::add, null, null, null);

        assertEquals("Hello", streamed.get(AWAIT.toMillis(), TimeUnit.MILLISECONDS).text());
        assertEquals(List.of("Hel", "lo"), tokens);
        assertTrue(diagnostics.isEmpty(), diagnostics.toString());
    }

    @Test
    void assemblesWholeResultFromTheSameStreamForBlockingCallers() throws Exception {
        String[] lines = {
                "data: {\"choices\":[{\"delta\":{\"content\":\"answer\"}}]}",
                "data: [DONE]"
        };
        OpenAiCompatibleInferenceClient client = client(stub(200, lines), "sk-test");

        assertEquals("answer", client.chat(prompt(64), null).text());
    }

    @Test
    void httpFailureNeverEchoesTheApiKey() {
        String apiKey = "sk-live-secret-value";
        StubHttpClient transport = stub(
                401,
                "{\"error\":\"invalid credential: Bearer " + apiKey + "\"}"
        );
        List<String> diagnostics = new ArrayList<>();
        OpenAiCompatibleInferenceClient client = client(transport, apiKey, diagnostics::add);

        Exception failure = assertThrows(
                Exception.class,
                () -> client.chat(prompt(0), null)
        );

        assertTrue(failure.getMessage().contains("status=401"), failure.getMessage());
        assertFalse(failure.getMessage().contains(apiKey));
        assertEquals(1, diagnostics.size(), diagnostics.toString());
        assertFalse(diagnostics.get(0).contains(apiKey), diagnostics.get(0));
    }

    @Test
    void stringifiedClientNeverContainsTheApiKey() {
        String apiKey = "sk-live-secret-value";
        OpenAiCompatibleInferenceClient client = client(stub(200), apiKey);

        assertFalse(client.toString().contains(apiKey));
        assertTrue(client.toString().contains(MODEL));
    }

    @Test
    void cancellingTheFutureClosesTheActiveResponseStream() throws Exception {
        BlockingSseStream blocking = new BlockingSseStream();
        List<String> diagnostics = new ArrayList<>();
        OpenAiCompatibleInferenceClient client = client(stub(200, () -> blocking), "sk-test", diagnostics::add);

        CompletableFuture<LlmInferenceResult> streamed = client.chatStream(prompt(0), token -> { }, null, null, null);
        assertTrue(blocking.awaitReading(AWAIT), "the reader thread must start consuming the stream");

        assertTrue(streamed.cancel(true));
        assertTrue(blocking.awaitClosed(AWAIT), "cancelling must abort the response stream");
        assertTrue(streamed.isCancelled());
        assertTrue(diagnostics.isEmpty(), diagnostics.toString());
    }

    @Test
    void shutdownClosesInFlightStreams() throws Exception {
        BlockingSseStream blocking = new BlockingSseStream();
        OpenAiCompatibleInferenceClient client = client(stub(200, () -> blocking), "sk-test");

        client.chatStream(prompt(0), token -> { }, null, null, null);
        assertTrue(blocking.awaitReading(AWAIT), "the reader thread must start consuming the stream");

        client.shutdown();

        assertTrue(blocking.awaitClosed(AWAIT), "shutdown must abort the response stream");
        assertFalse(client.isReady());
    }

    /**
     * A provider can send the response head and then stop. The request timeout only covers the head, so
     * without the armed deadline the reader would stay blocked on the body until the OS gave up, holding
     * an IO thread and its connection.
     */
    @Test
    void aStalledBodyIsAbortedByTheRequestDeadline() throws Exception {
        BlockingSseStream blocking = new BlockingSseStream();
        AtomicReference<Runnable> armed = new AtomicReference<>();
        LlmTimeoutScheduler scheduler = (delay, task) -> {
            armed.set(task);
            return () -> { };
        };
        OpenAiCompatibleInferenceClient client = clientWithDeadline(stub(200, () -> blocking), "sk-test", scheduler);

        CompletableFuture<LlmInferenceResult> streamed = client.chatStream(prompt(0), token -> { }, null, null, null);
        assertTrue(blocking.awaitReading(AWAIT), "the reader must be blocked on the body");
        assertNotNull(armed.get(), "the request must arm its deadline");

        armed.get().run();

        ExecutionException failure = assertThrows(ExecutionException.class, () -> streamed.get(5, TimeUnit.SECONDS));
        assertTrue(failure.getCause().getMessage().contains("REMOTE_LLM_STREAM_TIMEOUT"),
                "a deadline hit is a timeout, not a cancellation: " + failure.getCause().getMessage());
        assertTrue(blocking.awaitClosed(AWAIT), "the deadline must close the response stream");
    }

    @Test
    void rejectedDeadlinePreventsSubmissionEvenWhenDiagnosticsThrows() {
        var sent = new java.util.concurrent.atomic.AtomicInteger();
        var client = new OpenAiCompatibleInferenceClient(BASE_URL, "test", MODEL, AWAIT,
                message -> { throw new IllegalStateException(); }, LlmReasoningProfile.NONE,
                stub(200, () -> { sent.incrementAndGet(); return InputStream.nullInputStream(); }),
                Runnable::run, (delay, task) -> { throw new java.util.concurrent.RejectedExecutionException(); },
                LlmWireCompat.DEFAULT, WeavingConfiguration.DEFAULT_RESPONSE_LIMIT_BYTES);
        var result = client.chatStream(prompt(0), null, null, null, null);
        var failure = assertThrows(ExecutionException.class, () -> result.get(5, TimeUnit.SECONDS));
        assertEquals("REMOTE_LLM_DEADLINE_UNAVAILABLE", failure.getCause().getMessage());
        assertEquals(0, sent.get());
    }

    @Test
    void cancellationInterruptsHeaderWaitAndShutdownCompletesQueuedRequests() throws Exception {
        var waiting = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        var client = client(stub(200, () -> {
            waiting.countDown();
            try {
                if (!new CountDownLatch(1).await(5, TimeUnit.SECONDS)) throw new AssertionError("still waiting for headers");
            } catch (InterruptedException expected) {
                interrupted.countDown();
            }
            return InputStream.nullInputStream();
        }), "test");
        var request = client.chatStream(prompt(0), null, null, null, null);
        assertTrue(waiting.await(5, TimeUnit.SECONDS));
        assertTrue(request.cancel(true));
        assertTrue(interrupted.await(5, TimeUnit.SECONDS));

        var queued = new AtomicReference<Runnable>();
        var disarmed = new CountDownLatch(1);
        var idle = new OpenAiCompatibleInferenceClient(BASE_URL, "test", MODEL, AWAIT, null,
                LlmReasoningProfile.NONE, stub(200, () -> { throw new AssertionError("sent after shutdown"); }),
                queued::set, (delay, task) -> () -> {
                    disarmed.countDown();
                    throw new IllegalStateException();
                }, LlmWireCompat.DEFAULT, WeavingConfiguration.DEFAULT_RESPONSE_LIMIT_BYTES);
        var pending = idle.chatStream(prompt(0), null, null, null, null);
        idle.shutdown();
        assertTrue(pending.isCancelled());
        assertEquals(0, disarmed.getCount());
        queued.get().run();
    }

    @Test
    void theProviderErrorCodeTravelsWithTheHttpStatusAndTheBody() {
        StubHttpClient transport = stub(400,
                "{\"error\":{\"message\":\"model not found\",\"type\":\"invalid_request_error\","
                        + "\"code\":\"model_not_found\"}}");
        OpenAiCompatibleInferenceClient client = client(transport, "sk-test");

        Exception failure = assertThrows(
                Exception.class,
                () -> client.chat(prompt(0), null)
        );

        assertTrue(failure.getMessage().contains("status=400"), failure.getMessage());
        assertTrue(failure.getMessage().contains("code=model_not_found"), failure.getMessage());
    }

    @Test
    void aBareTopLevelCodeIsReadWhenTheGatewayUsesThatShape() {
        StubHttpClient transport = stub(429, "{\"code\":\"rate_limit_exceeded\",\"message\":\"slow down\"}");
        OpenAiCompatibleInferenceClient client = client(transport, "sk-test");

        Exception failure = assertThrows(
                Exception.class,
                () -> client.chat(prompt(0), null)
        );

        assertTrue(failure.getMessage().contains("code=rate_limit_exceeded"), failure.getMessage());
    }

    /**
     * A completion that stopped at the cap is usable, so its text stays; what may not happen is
     * handing a cut answer to a caller who cannot tell it from a whole one.
     */
    @Test
    void aLengthFinishIsReportedOnTheResultInsteadOfOnlyInALog() throws Exception {
        String[] lines = {
                "data: {\"choices\":[{\"delta\":{\"content\":\"half an answer\"},\"finish_reason\":\"length\"}]}",
                "data: [DONE]"
        };
        OpenAiCompatibleInferenceClient client = client(stub(200, lines), "sk-test");

        LlmInferenceResult result = client.chat(prompt(64), null);

        assertEquals("half an answer", result.text(), "the partial text is still the answer");
        assertTrue(result.truncated(), "the caller has to be able to tell this from a whole answer");
    }

    @Test
    void anOrdinaryCompletionIsNotMarkedTruncated() throws Exception {
        String[] lines = {
                "data: {\"choices\":[{\"delta\":{\"content\":\"whole answer\"},\"finish_reason\":\"stop\"}]}",
                "data: [DONE]"
        };
        OpenAiCompatibleInferenceClient client = client(stub(200, lines), "sk-test");

        assertFalse(client.chat(prompt(64), null).truncated());
    }

    // --- fixtures -----------------------------------------------------------------------------

    private static OpenAiCompatibleInferenceClient client(StubHttpClient transport, String apiKey) {
        return client(transport, apiKey, message -> { }, BASE_URL);
    }

    private static OpenAiCompatibleInferenceClient clientWithDeadline(
            StubHttpClient transport,
            String apiKey,
            LlmTimeoutScheduler timeoutScheduler
    ) {
        return new OpenAiCompatibleInferenceClient(
                BASE_URL,
                apiKey,
                MODEL,
                Duration.ofSeconds(30),
                message -> { },
                LlmReasoningProfile.NONE,
                transport,
                EXECUTOR,
                timeoutScheduler, LlmWireCompat.DEFAULT, WeavingConfiguration.DEFAULT_RESPONSE_LIMIT_BYTES
        );
    }

    private static OpenAiCompatibleInferenceClient client(
            StubHttpClient transport,
            String apiKey,
            Consumer<String> diagnostics
    ) {
        return client(transport, apiKey, diagnostics, BASE_URL);
    }

    private static OpenAiCompatibleInferenceClient client(StubHttpClient transport, String apiKey, String baseUrl) {
        return client(transport, apiKey, message -> { }, baseUrl);
    }

    private static OpenAiCompatibleInferenceClient client(
            StubHttpClient transport,
            String apiKey,
            Consumer<String> diagnostics,
            String baseUrl
    ) {
        return new OpenAiCompatibleInferenceClient(
                baseUrl,
                apiKey,
                MODEL,
                Duration.ofSeconds(30),
                diagnostics, LlmReasoningProfile.NONE, transport, EXECUTOR, null,
                LlmWireCompat.DEFAULT, WeavingConfiguration.DEFAULT_RESPONSE_LIMIT_BYTES
        );
    }

    private static StubHttpClient stub(int status, String... lines) {
        return new StubHttpClient(status, () -> sse(lines));
    }

    private static StubHttpClient stub(int status, Supplier<InputStream> body) {
        return new StubHttpClient(status, body);
    }

    private static LlmPrompt prompt(int maxTokens) {
        return prompt(messages(), sampling(), maxTokens, null);
    }

    private static LlmPrompt prompt(List<LlmChatMessage> messages,
                                    LLMPromptRequestPayload.SamplingPayload sampling,
                                    int maxTokens,
                                    Integer reasoningTier) {
        return new LlmPrompt(messages, List.of(), null, sampling, maxTokens, false, reasoningTier);
    }

    private static List<LlmChatMessage> messages() {
        return List.of(LlmChatMessage.system("sys"), LlmChatMessage.user("hi"));
    }

    private static LLMPromptRequestPayload.SamplingPayload sampling() {
        return LLMPromptRequestPayload.SamplingPayload.empty();
    }

    private static String role(JsonArray messages, int index) {
        return messages.get(index).getAsJsonObject().get("role").getAsString();
    }

    private static String content(JsonArray messages, int index) {
        return messages.get(index).getAsJsonObject().get("content").getAsString();
    }

    private static InputStream sse(String... lines) {
        return new ByteArrayInputStream((String.join("\n", lines) + "\n").getBytes(StandardCharsets.UTF_8));
    }

    private static final class BlockingSseStream extends InputStream {
        private final CountDownLatch reading = new CountDownLatch(1);
        private final CountDownLatch closed = new CountDownLatch(1);

        @Override
        public int read() throws IOException {
            reading.countDown();
            try {
                closed.await();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted", interrupted);
            }
            throw new IOException("REMOTE_STREAM_CLOSED");
        }

        @Override
        public void close() {
            closed.countDown();
        }

        boolean awaitReading(Duration timeout) throws InterruptedException {
            return reading.await(timeout.toMillis(), TimeUnit.MILLISECONDS);
        }

        boolean awaitClosed(Duration timeout) throws InterruptedException {
            return closed.await(timeout.toMillis(), TimeUnit.MILLISECONDS);
        }
    }

    private static final class StubHttpClient extends HttpClient {
        private final int status;
        private final Supplier<InputStream> body;

        StubHttpClient(int status, Supplier<InputStream> body) {
            this.status = status;
            this.body = body;
        }

        @Override
        public Optional<CookieHandler> cookieHandler() {
            return Optional.empty();
        }

        @Override
        public Optional<Duration> connectTimeout() {
            return Optional.of(Duration.ofSeconds(5));
        }

        @Override
        public Redirect followRedirects() {
            return Redirect.NEVER;
        }

        @Override
        public Optional<ProxySelector> proxy() {
            return Optional.empty();
        }

        @Override
        public SSLContext sslContext() {
            return null;
        }

        @Override
        public SSLParameters sslParameters() {
            return null;
        }

        @Override
        public Optional<Authenticator> authenticator() {
            return Optional.empty();
        }

        @Override
        public Version version() {
            return Version.HTTP_1_1;
        }

        @Override
        public Optional<Executor> executor() {
            return Optional.empty();
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> responseBodyHandler) {
            return (HttpResponse<T>) new StubResponse(status, request, body.get());
        }

        @Override
        public <T> CompletableFuture<HttpResponse<T>> sendAsync(
                HttpRequest request,
                HttpResponse.BodyHandler<T> responseBodyHandler
        ) {
            throw new UnsupportedOperationException("the client under test sends synchronously");
        }

        @Override
        public <T> CompletableFuture<HttpResponse<T>> sendAsync(
                HttpRequest request,
                HttpResponse.BodyHandler<T> responseBodyHandler,
                HttpResponse.PushPromiseHandler<T> pushPromiseHandler
        ) {
            throw new UnsupportedOperationException("the client under test sends synchronously");
        }
    }

    private static final class StubResponse implements HttpResponse<InputStream> {
        private final int status;
        private final HttpRequest request;
        private final InputStream body;

        StubResponse(int status, HttpRequest request, InputStream body) {
            this.status = status;
            this.request = request;
            this.body = body;
        }

        @Override
        public int statusCode() {
            return status;
        }

        @Override
        public HttpRequest request() {
            return request;
        }

        @Override
        public Optional<HttpResponse<InputStream>> previousResponse() {
            return Optional.empty();
        }

        @Override
        public HttpHeaders headers() {
            return HttpHeaders.of(Map.of("content-type", List.of("text/event-stream")), (name, value) -> true);
        }

        @Override
        public InputStream body() {
            return body;
        }

        @Override
        public Optional<SSLSession> sslSession() {
            return Optional.empty();
        }

        @Override
        public URI uri() {
            return request.uri();
        }

        @Override
        public HttpClient.Version version() {
            return HttpClient.Version.HTTP_1_1;
        }
    }
}
