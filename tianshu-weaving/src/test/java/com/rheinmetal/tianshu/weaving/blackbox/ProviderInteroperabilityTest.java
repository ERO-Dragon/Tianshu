package com.rheinmetal.tianshu.weaving.blackbox;

import com.rheinmetal.tianshu.weaving.contract.*;
import com.rheinmetal.tianshu.weaving.contract.LLMPromptRequestPayload.MessageItemPayload;
import com.rheinmetal.tianshu.weaving.contract.LLMSessionPayload.Action;
import com.rheinmetal.tianshu.weaving.settings.LlmWireCompat;
import com.rheinmetal.tianshu.weaving.settings.LlmWireCompat.ApiStyle;
import com.rheinmetal.tianshu.weaving.settings.LlmReasoningProfile;
import com.rheinmetal.tianshu.weaving.settings.LlmReasoningWire;
import com.rheinmetal.tianshu.weaving.service.LlmPrompt;
import com.rheinmetal.tianshu.weaving.service.LlmChatMessage;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import java.nio.file.Path;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class ProviderInteroperabilityTest {
    @TempDir Path root;

    private static final String RESPONSES = """
            {"status":"completed","output":[{"type":"reasoning","id":"rs_1","encrypted_content":"opaque","summary":[]},
            {"type":"message","content":[{"type":"output_text","text":"ok"}]}]}
            """;
    private static final String GEMINI = """
            {"candidates":[{"content":{"parts":[{"text":"ok"}]},"finishReason":"STOP"}]}
            """;
    private static final String CHAT = """
            {"choices":[{"message":{"content":"ok"},"finish_reason":"stop"}]}
            """;

    private static LLMPromptRequestPayload request(List<MessageItemPayload> messages) {
        return new LLMPromptRequestPayload("turn", messages, List.of(), null, false, true, 128, null, null);
    }

    private BlackBoxConfig config(String url, ApiStyle style, String header) {
        return new BlackBoxConfig(root, url).wireCompat(new LlmWireCompat(true,
                LlmWireCompat.MaxTokensField.MAX_TOKENS, style, header));
    }

    @ParameterizedTest
    @EnumSource(ApiStyle.class)
    void customAuthenticationReplacesTheDefaultAndRecoversFromUnauthorized(ApiStyle style) throws Exception {
        var authShapes = new java.util.concurrent.CopyOnWriteArrayList<Boolean>();
        String success = switch (style) {
            case CHAT_COMPLETIONS -> CHAT;
            case RESPONSES -> RESPONSES;
            case GEMINI -> GEMINI;
        };
        try (var endpoint = FakeOpenAiEndpoint.start((body, exchange) -> {
            var headers = exchange.getRequestHeaders();
            authShapes.add(!headers.containsKey("Authorization") && !headers.containsKey("x-goog-api-key")
                    && headers.containsKey("X-Test-Token"));
            boolean valid = "fixture-accepted".equals(headers.getFirst("X-Test-Token"));
            FakeOpenAiEndpoint.json(exchange, valid ? 200 : 401, valid ? success : "{\"error\":{\"code\":\"unauthorized\"}}");
        })) {
            var prompt = request(List.of(MessageItemPayload.user("ask")));
            for (boolean correct : List.of(false, true)) {
                String key = correct ? "fixture-accepted" : "fixture-rejected";
                try (var driver = BlackBoxDriver.start(config(endpoint.baseUrl(), style, "X-Test-Token").apiKey(key))) {
                    var result = driver.prompt(prompt).result();
                    if (correct) assertEquals("ok", result.text(), result::errorMessage);
                    else {
                        assertEquals("LLM_INFERENCE_FAILED", result.errorCode());
                        assertTrue(result.errorMessage().contains("401"));
                        assertFalse(result.errorMessage().contains(key));
                    }
                }
            }
            assertEquals(List.of(true, true), authShapes);
        }
    }

    enum Change { MODEL, ENDPOINT, PROTOCOL }

    @Test
    void registeredGenerationServiceRetainsTruncationCallsAndContinuation() throws Exception {
        String capped = """
                {"status":"incomplete","incomplete_details":{"reason":"max_output_tokens"},"output":[
                {"type":"reasoning","id":"r","encrypted_content":"opaque","summary":[{"text":"hint"}]},
                {"type":"function_call","call_id":"c","arguments":"{}","name":"lookup"}]}
                """;
        try (var endpoint = FakeOpenAiEndpoint.start((body, exchange) -> FakeOpenAiEndpoint.json(exchange, 200, capped));
             var driver = BlackBoxDriver.start(config(endpoint.baseUrl(), ApiStyle.RESPONSES, ""))) {
            var service = driver.generationService();
            assertFalse(service.supportsThinkingHistory());
            var prompt = new LlmPrompt(List.of(LlmChatMessage.user("ask")), List.of(LLMToolSpecPayload.noArguments("lookup", "")),
                    "required", null, 64, true, null);
            var block = service.chat(prompt, ignored -> {});
            var thought = new StringBuilder();
            var stream = service.chatStream(prompt, ignored -> {}, thought::append, ignored -> {});
            assertTrue(block.truncated() && stream.truncated());
            assertEquals(List.of(new LLMToolCallPayload("c", "lookup", "{}")), block.toolCalls());
            assertEquals(block.toolCalls(), stream.toolCalls());
            assertNotNull(block.continuation());
            assertEquals(block.continuation(), stream.continuation());
            assertEquals("hint", block.thinkingContent());
            assertEquals("hint", thought.toString());
            assertEquals(2, endpoint.requests().size());
        }
        try (var endpoint = FakeOpenAiEndpoint.start((body, exchange) -> FakeOpenAiEndpoint.json(exchange, 200, CHAT));
             var driver = BlackBoxDriver.start(config(endpoint.baseUrl(), ApiStyle.CHAT_COMPLETIONS, "").reasoning(
                     new LlmReasoningProfile(LlmReasoningWire.DEEPSEEK_THINKING, true, List.of("high"), 1)))) {
            assertTrue(driver.generationService().supportsThinkingHistory());
        }
    }

    @Test
    void unknownWindowAndLastCommittedMeasurementSurviveFailureAndRestart() throws Exception {
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        try (var endpoint = FakeOpenAiEndpoint.start((body, exchange) -> {
            if (calls.incrementAndGet() > 1) FakeOpenAiEndpoint.json(exchange, 500, "{}");
            else FakeOpenAiEndpoint.json(exchange, 200, "{\"usage\":{\"prompt_tokens\":40,\"completion_tokens\":1}," + CHAT.strip().substring(1));
        })) {
            var settings = config(endpoint.baseUrl(), ApiStyle.CHAT_COMPLETIONS, "").contextWindowTokens(0);
            String owner = "module.blackbox";
            String id;
            LLMSessionResultPayload.ContextUsage context;
            try (var driver = BlackBoxDriver.start(settings)) {
                id = driver.session(owner, new LLMSessionPayload(Action.CREATE, null, null)).sessionId();
                var payload = new LLMSessionPayload(Action.STATUS, id, null);
                assertNull(driver.session(owner, payload).contextUsage().remainingPromptTokens());
                var req = request(List.of(MessageItemPayload.user("ask"))).inSession(id);
                assertTrue(driver.prompt(req).result().isCompleted());
                context = driver.session(owner, payload).contextUsage();
                assertEquals(40, context.lastRequest().promptTokens());
                assertNull(context.lastRequest().windowPercent());
                assertFalse(driver.prompt(req).result().isCompleted());
                assertEquals(context, driver.session(owner, payload).contextUsage());
                driver.session(owner, new LLMSessionPayload(Action.CLOSE, id, null));
            }
            try (var driver = BlackBoxDriver.start(settings)) {
                driver.session(owner, new LLMSessionPayload(Action.RESUME, id, null));
                var restored = driver.session(owner, new LLMSessionPayload(Action.STATUS, id, null)).contextUsage();
                assertEquals(context.lastRequest(), restored.lastRequest());
                assertEquals(context.messageCount(), restored.messageCount());
                assertNull(restored.remainingPromptTokens());
            }
        }
    }

    @Test
    void invalidGeminiModelFailsStartupBeforeContactingTheGateway() throws Exception {
        try (var endpoint = FakeOpenAiEndpoint.start((body, exchange) -> FakeOpenAiEndpoint.json(exchange, 200, GEMINI));
             var driver = BlackBoxDriver.start(config(endpoint.baseUrl(), ApiStyle.GEMINI, "").model("invalid/path"),
                     com.rheinmetal.tianshu.weaving.runtime.LlmRuntimeState.FAILED)) {
            var status = driver.primitive(LLMPrimitiveQueryPayload.status("invalid")).runtimeSnapshot();
            assertFalse(status.ready());
            assertEquals("tianshu.runtime.module.weaving.remote_incomplete", status.failureMessage());
            assertTrue(driver.logs().stream().anyMatch(line -> line.contains("LLM_INVALID_MODEL_ID")));
            assertTrue(endpoint.requests().isEmpty());
        }
    }

    @Test
    void tierAndUsageSnapshotsFollowTheActiveConfigurationAcrossUnload() throws Exception {
        var wire = LlmReasoningWire.OPENAI_EFFORT;
        var profiles = List.of(LlmReasoningProfile.NONE, new LlmReasoningProfile(wire, true, List.of(), 0),
                new LlmReasoningProfile(wire, false, List.of("low", "high"), 0),
                new LlmReasoningProfile(wire, true, List.of("high"), 1));
        try (var endpoint = FakeOpenAiEndpoint.start((body, exchange) -> FakeOpenAiEndpoint.json(exchange, 200,
                "{\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":3},\"choices\":[{\"message\":{\"content\":\"ok\"},\"finish_reason\":\"stop\"}]}"))) {
            for (int index = 0; index < profiles.size(); index++) {
                var profile = profiles.get(index);
                var cfg = config(endpoint.baseUrl(), ApiStyle.CHAT_COMPLETIONS, "").model("model-" + index).reasoning(profile);
                try (var driver = BlackBoxDriver.start(cfg)) {
                    var status = LLMPrimitiveQueryPayload.status("discover");
                    var usage = LLMPrimitiveQueryPayload.usage("mine");
                    var active = driver.primitive(status).runtimeSnapshot();
                    assertTrue(active.ready());
                    assertEquals("custom", active.providerId());
                    assertEquals("model-" + index, active.modelId());
                    assertEquals(profile.levels(), active.reasoningLevels());
                    assertEquals(profile.tierCount(), active.reasoningTierCount());
                    assertEquals(profile.includesNoThinking(), active.reasoningIncludesNoThinking());
                    assertEquals(profile.defaultTier(), active.reasoningDefaultTier());
                    assertEquals(0, driver.primitive(usage).usage().requests());
                    var prompt = new LLMPromptRequestPayload("selected", List.of(MessageItemPayload.user("ask")), false, false,
                            128, active.reasoningDefaultTier(), null);
                    assertTrue(driver.prompt(prompt).result().isCompleted());
                    var sent = endpoint.requests().getLast().get("reasoning_effort");
                    String expected = List.of("", "none", "low", "high").get(index);
                    assertEquals(expected, sent == null ? "" : sent.getAsString());
                    var used = driver.primitive(usage).usage();
                    assertEquals(1, used.requests());
                    assertEquals(10, used.inputTokens());
                    driver.moduleService().unload();
                    var stopped = driver.primitive(status).runtimeSnapshot();
                    assertFalse(stopped.ready());
                    assertEquals(active.modelId(), stopped.modelId());
                    assertEquals(active.providerId(), stopped.providerId());
                    assertEquals(active.reasoningLevels(), stopped.reasoningLevels());
                    assertTrue(stopped.sampledAtMillis() >= active.sampledAtMillis());
                    assertNotNull(stopped.failureMessage());
                    assertEquals(used, driver.primitive(usage).usage());
                }
            }
        }
    }

    @Test
    void budgetOnlyGeminiEndpointAcceptsOffAndExplicitlyRejectsNamedTiers() throws Exception {
        try (var endpoint = FakeOpenAiEndpoint.start((body, exchange) -> {
            var config = body.getAsJsonObject("generationConfig").getAsJsonObject("thinkingConfig");
            if (config.has("thinkingBudget") && config.get("thinkingBudget").getAsInt() == 0)
                FakeOpenAiEndpoint.json(exchange, 200, GEMINI);
            else FakeOpenAiEndpoint.json(exchange, 400,
                    "{\"error\":{\"param\":\"generationConfig.thinkingConfig.thinkingLevel\",\"code\":\"unsupported_value\"}}");
        }); var driver = BlackBoxDriver.start(config(endpoint.baseUrl(), ApiStyle.GEMINI, "").reasoning(
                new LlmReasoningProfile(LlmReasoningWire.OPENAI_EFFORT, true, List.of("high"), 1)))) {
            for (int tier = 0; tier <= 1; tier++) {
                var req = new LLMPromptRequestPayload("budget", List.of(MessageItemPayload.user("ask")), false, false, 64, tier, null);
                var result = driver.prompt(req).result();
                if (tier == 0) assertTrue(result.isCompleted(), result::errorMessage);
                else assertEquals("LLM_REASONING_TIER_UNSUPPORTED", result.errorCode());
            }
            assertEquals(2, endpoint.requests().size());
        }
    }

    @Test
    void malformedSameOriginResponsesReasoningIsRejectedBeforeSending() throws Exception {
        try (var endpoint = FakeOpenAiEndpoint.start((body, exchange) -> FakeOpenAiEndpoint.json(exchange, 200, RESPONSES));
             var driver = BlackBoxDriver.start(config(endpoint.baseUrl(), ApiStyle.RESPONSES, ""))) {
            var user = MessageItemPayload.user("first");
            var first = driver.prompt(request(List.of(user))).result().assistantMessage();
            for (String raw : List.of("[]", "{", "{\"type\":\"message\"}")) {
                var continuation = new LLMContinuation(first.continuation().origin(), List.of(raw), List.of());
                var edited = new MessageItemPayload("assistant", first.content(), "", List.of(), "", continuation);
                assertEquals("LLM_INVALID_CONTINUATION", driver.prompt(request(List.of(user, edited, user))).result().errorCode());
            }
            assertEquals(1, endpoint.requests().size());
        }
    }

    @ParameterizedTest
    @EnumSource(ApiStyle.class)
    void emptyToolCatalogOmitsChoicesAndSilentResponseRollsBack(ApiStyle style) throws Exception {
        var done = new java.util.concurrent.CountDownLatch(1);
        var queries = new java.util.concurrent.atomic.AtomicInteger();
        try (var endpoint = FakeOpenAiEndpoint.start((body, exchange) -> {
            if (queries.incrementAndGet() == 1) {
                FakeOpenAiEndpoint.beginSse(exchange);
                done.await(12, java.util.concurrent.TimeUnit.SECONDS);
            } else FakeOpenAiEndpoint.json(exchange, 200, switch (style) {
                case CHAT_COMPLETIONS -> CHAT;
                case RESPONSES -> RESPONSES;
                case GEMINI -> GEMINI;
            });
        }); var driver = BlackBoxDriver.start(config(endpoint.baseUrl(), style, "").requestTimeoutSeconds(1))) {
            var owner = "module.blackbox";
            var id = driver.session(owner, new LLMSessionPayload(Action.CREATE, null, null)).sessionId();
            var request = new LLMPromptRequestPayload("silent", List.of(MessageItemPayload.user("wait")), List.of(), "auto",
                    true, false, 64, null, null, id);
            var result = driver.prompt(request);
            done.countDown();
            assertEquals("FAILED", result.result().status());
            assertTrue(result.result().errorMessage().contains("TIMEOUT"), result.result()::errorMessage);
            assertEquals("FAILED", result.orderedChunks().getLast().finishType());
            var sent = endpoint.onlyRequest();
            assertFalse(sent.has("tools") || sent.has("toolConfig") || sent.has("tool_choice"));
            assertTrue(driver.session(owner, new LLMSessionPayload(Action.READ, id, null)).messages().isEmpty());
            assertEquals("ok", driver.prompt(request(List.of(MessageItemPayload.user("retry"))).inSession(id)).result().text());
        } finally {
            done.countDown();
        }
    }

    @ParameterizedTest
    @EnumSource(ApiStyle.class)
    void onlyChatNegotiatesAndRemembersTheTokenLimitSpelling(ApiStyle style) throws Exception {
        String error = "{\"error\":{\"code\":\"unknown_parameter\",\"param\":\"max_tokens\"}}";
        try (var endpoint = FakeOpenAiEndpoint.start((body, exchange) -> {
            if (body.has("max_completion_tokens")) FakeOpenAiEndpoint.json(exchange, 200, CHAT);
            else FakeOpenAiEndpoint.json(exchange, 400, error);
        }); var driver = BlackBoxDriver.start(config(endpoint.baseUrl(), style, ""))) {
            var prompt = request(List.of(MessageItemPayload.user("limit")));
            for (int i = 0; i < 2; i++) {
                var result = driver.prompt(prompt).result();
                if (style == ApiStyle.CHAT_COMPLETIONS) assertEquals("ok", result.text(), result::errorMessage);
                else assertEquals("LLM_INFERENCE_FAILED", result.errorCode());
            }
            var sent = endpoint.requests();
            if (style == ApiStyle.CHAT_COMPLETIONS) {
                assertEquals(3, sent.size());
                assertEquals(128, sent.getFirst().get("max_tokens").getAsInt());
                for (var retry : sent.subList(1, 3)) {
                    assertFalse(retry.has("max_tokens"));
                    assertEquals(128, retry.get("max_completion_tokens").getAsInt());
                }
            } else assertEquals(2, sent.size());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void geminiMapsRolesGenerationSettingsAndToolChoice(boolean stream) throws Exception {
        try (var endpoint = FakeOpenAiEndpoint.start((body, exchange) -> {
            if (stream) FakeOpenAiEndpoint.sse(exchange, "data: " + GEMINI.strip());
            else FakeOpenAiEndpoint.json(exchange, 200, GEMINI);
        }); var driver = BlackBoxDriver.start(config(endpoint.baseUrl(), ApiStyle.GEMINI, ""))) {
            var turns = List.of(MessageItemPayload.system("rules"), MessageItemPayload.user("one"), MessageItemPayload.user("two"),
                    MessageItemPayload.assistant("three"), MessageItemPayload.user("four"));
            var modes = java.util.Map.of("none", "NONE", "auto", "AUTO", "required", "ANY");
            var tools = List.of(LLMToolSpecPayload.noArguments("lookup", ""));
            for (var mode : modes.entrySet()) {
                var prompt = new LLMPromptRequestPayload("native", turns, tools, mode.getKey(), stream, true, 128, null,
                        new LLMPromptRequestPayload.SamplingPayload(0.5f, 0.75f, null, null));
                assertEquals("ok", driver.prompt(prompt).result().text());
                var sent = endpoint.requests().getLast();
                var messages = sent.getAsJsonArray("contents");
                assertEquals(3, messages.size());
                var userParts = messages.get(0).getAsJsonObject().getAsJsonArray("parts");
                assertEquals("one", userParts.get(0).getAsJsonObject().get("text").getAsString());
                assertEquals("two", userParts.get(1).getAsJsonObject().get("text").getAsString());
                assertEquals("model", messages.get(1).getAsJsonObject().get("role").getAsString());
                assertEquals("rules", sent.getAsJsonObject("systemInstruction").getAsJsonArray("parts").get(0).getAsJsonObject().get("text").getAsString());
                var settings = sent.getAsJsonObject("generationConfig");
                assertEquals(128, settings.get("maxOutputTokens").getAsInt());
                assertEquals(0.5, settings.get("temperature").getAsDouble());
                assertEquals(0.75, settings.get("topP").getAsDouble());
                assertEquals("lookup", sent.getAsJsonArray("tools").get(0).getAsJsonObject().getAsJsonArray("functionDeclarations")
                        .get(0).getAsJsonObject().get("name").getAsString());
                assertEquals(mode.getValue(), sent.getAsJsonObject("toolConfig").getAsJsonObject("functionCallingConfig").get("mode").getAsString());
            }
            assertTrue(driver.prompt(request(turns)).result().isCompleted());
            var bare = endpoint.requests().getLast();
            assertFalse(bare.has("tools"));
            assertFalse(bare.has("toolConfig"));
        }
    }

    @ParameterizedTest
    @EnumSource(ApiStyle.class)
    void cancellingBeforeHeadersAndAfterFirstChunkReleasesTheExchangeAndAllowsRetry(ApiStyle style) throws Exception {
        String frame = switch (style) {
            case RESPONSES -> "{\"type\":\"response.output_text.delta\",\"delta\":\"prefix\"}";
            case GEMINI -> "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"prefix\"}]}}]}";
            case CHAT_COMPLETIONS -> "{\"choices\":[{\"delta\":{\"content\":\"prefix\"}}]}";
        };
        String success = switch (style) {
            case CHAT_COMPLETIONS -> CHAT;
            case RESPONSES -> RESPONSES;
            case GEMINI -> GEMINI;
        };
        for (boolean sendPrefix : List.of(false, true)) {
            var arrived = new java.util.concurrent.CountDownLatch(1);
            var release = new java.util.concurrent.CountDownLatch(1);
            var disconnected = new java.util.concurrent.CountDownLatch(1);
            var exchanges = new java.util.concurrent.atomic.AtomicInteger();
            try (var endpoint = FakeOpenAiEndpoint.start((body, exchange) -> {
                if (exchanges.incrementAndGet() > 1) {
                    FakeOpenAiEndpoint.json(exchange, 200, success);
                    return;
                }
                try {
                    if (sendPrefix) {
                        FakeOpenAiEndpoint.beginSse(exchange);
                        FakeOpenAiEndpoint.write(exchange, "data: " + frame + "\n\n");
                    }
                    arrived.countDown();
                    if (!release.await(10, java.util.concurrent.TimeUnit.SECONDS)) return;
                    if (!sendPrefix) FakeOpenAiEndpoint.beginSse(exchange);
                    String heartbeat = ":" + " ".repeat(8192) + "\n\n";
                    for (int i = 0; i < 256; i++) FakeOpenAiEndpoint.write(exchange, heartbeat);
                } catch (java.io.IOException closed) {
                    disconnected.countDown();
                }
            }); var driver = BlackBoxDriver.start(config(endpoint.baseUrl(), style, ""))) {
                String owner = "module.blackbox";
                var id = driver.session(owner, new LLMSessionPayload(Action.CREATE, null, null)).sessionId();
                var req = new LLMPromptRequestPayload("cancel", List.of(MessageItemPayload.user("work")), true, false, 64, null).inSession(id);
                var pending = driver.promptAsync(req);
                try {
                    assertTrue(arrived.await(5, java.util.concurrent.TimeUnit.SECONDS));
                    if (sendPrefix) {
                        long until = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
                        while (pending.chunks().isEmpty() && System.nanoTime() < until) Thread.sleep(10);
                        assertFalse(pending.chunks().isEmpty());
                    }
                    driver.cancel(pending.request());
                    var stopped = driver.await(pending);
                    assertEquals("CANCELLED", stopped.result().status());
                    assertEquals("CANCELLED", stopped.orderedChunks().getLast().finishType());
                } finally {
                    release.countDown();
                }
                assertTrue(disconnected.await(5, java.util.concurrent.TimeUnit.SECONDS), "Upstream did not observe closure");
                assertTrue(driver.session(owner, new LLMSessionPayload(Action.READ, id, null)).messages().isEmpty());
                var retry = driver.prompt(request(List.of(MessageItemPayload.user("retry"))).inSession(id)).result();
                assertEquals("ok", retry.text(), retry::errorMessage);
                assertEquals(2, exchanges.get());
            }
        }
    }

    @Test
    void signedToolPartsMustReferenceEachCallExactlyOnce() throws Exception {
        String signed = """
                {"candidates":[{"content":{"parts":[{"text":"hint","thought":true,"thoughtSignature":"thought"},
                {"text":"visible"},{"functionCall":{"id":"call","name":"lookup","args":{"n":1}},"thoughtSignature":"tool"}]},
                "finishReason":"STOP"}]}
                """;
        try (var endpoint = FakeOpenAiEndpoint.start((body, exchange) -> FakeOpenAiEndpoint.json(exchange, 200,
                body.getAsJsonArray("contents").size() == 1 ? signed : GEMINI));
             var driver = BlackBoxDriver.start(config(endpoint.baseUrl(), ApiStyle.GEMINI, ""))) {
            var user = MessageItemPayload.user("first");
            var tool = MessageItemPayload.toolResult("call", "42");
            var original = driver.prompt(request(List.of(user))).result().assistantMessage();
            var state = original.continuation();
            var text = state.signatures().getFirst();
            var call = state.signatures().getLast();
            for (var parts : List.of(List.of(text), List.of(call, call),
                    List.of(new LLMContinuation.SignedPart("other", "", false, "tool")))) {
                var edited = new MessageItemPayload("assistant", original.content(), "", original.toolCalls(), "",
                        new LLMContinuation(state.origin(), List.of(), parts));
                assertEquals("LLM_INVALID_CONTINUATION", driver.prompt(request(List.of(user, edited, tool))).result().errorCode());
            }
            var withoutOrigin = new MessageItemPayload("assistant", "", "", original.toolCalls(), "",
                    new LLMContinuation("", List.of(), state.signatures()));
            assertEquals("LLM_INVALID_CONTINUATION", driver.prompt(request(List.of(user, withoutOrigin, tool))).result().errorCode());
            var malformed = MessageItemPayload.assistantToolCalls("", List.of(new LLMToolCallPayload("call", "lookup", "[]")));
            assertEquals("LLM_INVALID_TOOL_ARGUMENTS", driver.prompt(request(List.of(user, malformed, tool))).result().errorCode());
            var badChoice = new LLMPromptRequestPayload("bad", List.of(user), List.of(LLMToolSpecPayload.noArguments("lookup", "")),
                    "unexpected", false, false, 128, null, null);
            assertEquals("LLM_INVALID_TOOL_CHOICE", driver.prompt(badChoice).result().errorCode());
            assertEquals(1, endpoint.requests().size());
            var replay = driver.prompt(request(List.of(user, original, tool))).result();
            assertTrue(replay.isCompleted(), replay::errorMessage);
            assertNull(replay.continuation());
            var actual = endpoint.requests().getLast().getAsJsonArray("contents").get(1).getAsJsonObject();
            var expected = com.google.gson.JsonParser.parseString(signed).getAsJsonObject().getAsJsonArray("candidates")
                    .get(0).getAsJsonObject().getAsJsonObject("content").getAsJsonArray("parts");
            assertEquals(expected, actual.getAsJsonArray("parts"));
        }
    }

    @ParameterizedTest
    @EnumSource(Change.class)
    void changedOriginRejectsArchivedAndCallerManagedContinuationWithoutAnExchange(Change change) throws Exception {
        FakeOpenAiEndpoint.Handler reply = (body, exchange) -> FakeOpenAiEndpoint.json(exchange, 200,
                body.has("contents") ? GEMINI : RESPONSES);
        try (var original = FakeOpenAiEndpoint.start(reply); var other = FakeOpenAiEndpoint.start(reply)) {
            var user = MessageItemPayload.user("first");
            var next = MessageItemPayload.user("next");
            String owner = "module.blackbox";
            String id;
            MessageItemPayload assistant;
            try (var driver = BlackBoxDriver.start(config(original.baseUrl(), ApiStyle.RESPONSES, ""))) {
                id = driver.session(owner, new LLMSessionPayload(Action.CREATE, null, null)).sessionId();
                var first = driver.prompt(request(List.of(user)).inSession(id)).result();
                assertTrue(first.isCompleted(), first::errorMessage);
                assistant = first.assistantMessage();
                assertNotNull(assistant.continuation());
                driver.session(owner, new LLMSessionPayload(Action.CLOSE, id, null));
            }
            var target = change == Change.ENDPOINT ? other : original;
            var settings = config(target.baseUrl(), change == Change.PROTOCOL ? ApiStyle.GEMINI : ApiStyle.RESPONSES, "");
            if (change == Change.MODEL) settings.model("another-model");
            try (var driver = BlackBoxDriver.start(settings)) {
                var history = List.of(user, assistant);
                assertEquals(history, driver.session(owner, new LLMSessionPayload(Action.RESUME, id, null)).messages());
                assertEquals("LLM_CONTINUATION_MISMATCH", driver.prompt(request(List.of(next)).inSession(id)).result().errorCode());
                assertEquals("LLM_CONTINUATION_MISMATCH", driver.prompt(request(List.of(user, assistant, next))).result().errorCode());
                assertEquals(history, driver.session(owner, new LLMSessionPayload(Action.READ, id, null)).messages());
                assertEquals(1, original.requests().size());
                assertTrue(other.requests().isEmpty());
                var fresh = driver.session(owner, new LLMSessionPayload(Action.CREATE, null, null)).sessionId();
                assertTrue(driver.prompt(request(List.of(next)).inSession(fresh)).result().isCompleted());
                assertTrue(driver.prompt(request(List.of(user, MessageItemPayload.assistant(assistant.content()), next))).result().isCompleted());
                assertEquals(3, original.requests().size() + other.requests().size());
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void responsesRefusalAndSummarySurviveBothDeliveryModes(boolean stream) throws Exception {
        String result = """
                {"status":"completed","output":[{"type":"reasoning","summary":[{"text":"summary"}]},
                {"type":"message","content":[{"type":"refusal","refusal":"declined"}]}]}
                """.replace("\n", "");
        try (var endpoint = FakeOpenAiEndpoint.start((body, exchange) -> {
            if (stream) FakeOpenAiEndpoint.sse(exchange,
                    "data: {\"type\":\"response.refusal.delta\",\"delta\":\"decl\"}",
                    "data: {\"type\":\"response.completed\",\"response\":" + result + "}");
            else FakeOpenAiEndpoint.json(exchange, 200, result);
        }); var driver = BlackBoxDriver.start(config(endpoint.baseUrl(), ApiStyle.RESPONSES, ""))) {
            var input = List.of(MessageItemPayload.system("system"), MessageItemPayload.user("question"));
            var req = new LLMPromptRequestPayload("refusal", input, List.of(LLMToolSpecPayload.noArguments("lookup", "")),
                    "auto", stream, true, 128, null, new LLMPromptRequestPayload.SamplingPayload(0.5f, 0.75f, null, null));
            var response = driver.prompt(req);
            var done = response.result();
            assertTrue(done.isCompleted(), done::errorMessage);
            assertEquals("declined", done.text());
            assertEquals("summary", done.thinkingContent());
            assertNull(done.continuation());
            if (stream) assertEquals(done.text(), response.orderedChunks().stream().map(LLMPromptStreamChunkPayload::text)
                    .collect(java.util.stream.Collectors.joining()));
            var sent = endpoint.onlyRequest();
            assertFalse(sent.get("store").getAsBoolean());
            assertEquals("reasoning.encrypted_content", sent.getAsJsonArray("include").get(0).getAsString());
            var messages = sent.getAsJsonArray("input");
            assertEquals("system", messages.get(0).getAsJsonObject().get("role").getAsString());
            assertEquals("question", messages.get(1).getAsJsonObject().get("content").getAsString());
            var function = sent.getAsJsonArray("tools").get(0).getAsJsonObject();
            assertEquals("function", function.get("type").getAsString());
            assertEquals("lookup", function.get("name").getAsString());
            assertEquals(128, sent.get("max_output_tokens").getAsInt());
            assertEquals(0.5, sent.get("temperature").getAsDouble());
            assertEquals(0.75, sent.get("top_p").getAsDouble());
        }
    }
}
