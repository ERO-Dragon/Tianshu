package com.rheinmetal.tianshu.weaving.blackbox;

import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.weaving.contract.LLMPrimitiveQueryPayload;
import com.rheinmetal.tianshu.weaving.contract.LLMPromptRequestPayload;
import com.rheinmetal.tianshu.weaving.contract.LLMPromptResultPayload;
import com.rheinmetal.tianshu.weaving.contract.LLMPromptStreamChunkPayload;
import com.rheinmetal.tianshu.weaving.contract.LLMToolSpecPayload;
import com.rheinmetal.tianshu.weaving.contract.LLMSessionPayload;
import com.rheinmetal.tianshu.weaving.protocol.LlmCapabilities;
import com.rheinmetal.tianshu.weaving.contract.LLMPromptRequestPayload.MessageItemPayload;
import com.rheinmetal.tianshu.weaving.settings.LlmReasoningProfile;
import com.rheinmetal.tianshu.weaving.settings.LlmReasoningWire;
import com.rheinmetal.tianshu.weaving.settings.LlmWireCompat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Black-box chat scenarios: the real module, its real OpenAI-compatible client, and a real socket.
 */
class WeavingBlackBoxChatTest {
    @TempDir
    Path tempDir;

    @Test
    void statusIdentifiesTheModelAndUsageIsLimitedToTheEnvelopeSource() throws Exception {
        try (var endpoint = FakeOpenAiEndpoint.start((body, exchange) ->
                FakeOpenAiEndpoint.sse(exchange, completion("answer", 12, 3, "reasoning_content", "")));
             var driver = BlackBoxDriver.start(new BlackBoxConfig(tempDir, endpoint.baseUrl()).model("lab-model"))) {
            var status = driver.primitive(LLMPrimitiveQueryPayload.status("status")).runtimeSnapshot();
            assertEquals("lab-model", status.modelId());
            assertEquals("custom", status.providerId());
            driver.prompt(payload("gen", false));
            var query = new LLMPrimitiveQueryPayload("usage", "USAGE", "module.blackbox", null, null, null, null);
            var mine = driver.primitive(query).usage();
            assertEquals(12, mine.inputTokens());
            assertEquals(3, mine.outputTokens());
            assertEquals(0, driver.primitive("module.other", query).usage().requests());
            assertEquals(1, endpoint.requests().size());
        }
    }

    @Test
    void endpointsRejectTheWrongContextModeBeforeCallingTheProvider() throws Exception {
        try (var endpoint = FakeOpenAiEndpoint.start((body, exchange) -> FakeOpenAiEndpoint.sse(exchange, "data: [DONE]"));
             var driver = BlackBoxDriver.start(new BlackBoxConfig(tempDir, endpoint.baseUrl()))) {
            var request = payload("mixed", true);
            var basic = driver.await(driver.promptAsync(request, LlmCapabilities.LLM_REQUEST));
            assertEquals("LLM_SESSION_ID_REQUIRED", basic.result().errorCode());
            var advanced = driver.await(driver.promptAsync(request.inSession("foreign"), LlmCapabilities.LLM_REQUEST_ADVANCED));
            assertEquals("LLM_ADVANCED_SESSION_ID", advanced.result().errorCode());
            assertTrue(endpoint.requests().isEmpty());
        }
    }

    @Test
    void sessionStatusMeasuresTheCommittedContextWithoutAnInferenceRequest() throws Exception {
        try (var endpoint = FakeOpenAiEndpoint.start((body, exchange) ->
                FakeOpenAiEndpoint.sse(exchange, completion("answer", 12, 3, "reasoning_content", "")))) {
            for (int window : List.of(32_768, 0)) {
                var config = new BlackBoxConfig(tempDir, endpoint.baseUrl()).contextWindowTokens(window);
                try (var driver = BlackBoxDriver.start(config)) {
                    String owner = "module.blackbox";
                    var id = driver.session(owner, new LLMSessionPayload(LLMSessionPayload.Action.CREATE, null, "sys",
                            List.of(LLMToolSpecPayload.noArguments("lookup", "description".repeat(100))))).sessionId();
                    var query = new LLMSessionPayload(LLMSessionPayload.Action.STATUS, id, null);
                    var status = driver.session(owner, query);
                    assertNull(status.errorCode());
                    assertTrue(status.messages().isEmpty());
                    assertEquals(1, status.contextUsage().messageCount());
                    assertTrue(status.contextUsage().estimatedPromptTokens() > 100);
                    assertEquals(window, status.contextUsage().contextWindowTokens());
                    if (window == 0) {
                        assertNull(status.contextUsage().remainingPromptTokens());
                    } else {
                        assertEquals(status.contextUsage().promptBudgetTokens() - status.contextUsage().estimatedPromptTokens(),
                                status.contextUsage().remainingPromptTokens());
                    }
                    driver.session(owner, new LLMSessionPayload(LLMSessionPayload.Action.CLOSE, id, null));
                    assertEquals(status.contextUsage(), driver.session(owner, query).contextUsage());
                    assertEquals("LLM_SESSION_NOT_FOUND", driver.session("other", query).errorCode());
                }
            }
            assertTrue(endpoint.requests().isEmpty());
        }
    }

    @Test
    void statusRetainsOnlyTheLatestCommittedProviderMeasurement() throws Exception {
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        try (var endpoint = FakeOpenAiEndpoint.start((body, exchange) -> {
            int turn = calls.incrementAndGet();
            if (turn == 3) {
                FakeOpenAiEndpoint.sse(exchange, "data: {\"choices\":[{\"delta\":{\"content\":\"ok\"}}]}", "data: [DONE]");
            } else {
                FakeOpenAiEndpoint.sse(exchange, completion("ok", turn == 1 ? 8192 : 0, 3, "reasoning_content", ""));
            }
        })) {
            var config = new BlackBoxConfig(tempDir, endpoint.baseUrl()).contextWindowTokens(32768);
            String owner = "module.blackbox";
            String id;
            try (var driver = BlackBoxDriver.start(config)) {
                id = driver.session(owner, new LLMSessionPayload(LLMSessionPayload.Action.CREATE, null, null)).sessionId();
                assertTrue(driver.prompt(payload("first", true).inSession(id)).result().usage().promptTokensReported());
            }
            try (var driver = BlackBoxDriver.start(config.contextWindowTokens(0))) {
                var query = new LLMSessionPayload(LLMSessionPayload.Action.STATUS, id, null);
                var measurement = driver.session(owner, query).contextUsage().lastRequest();
                assertEquals(8192, measurement.promptTokens());
                assertEquals(32768, measurement.contextWindowTokens());
                assertEquals(25.0, measurement.windowPercent());
                driver.session(owner, new LLMSessionPayload(LLMSessionPayload.Action.RESUME, id, null));
                assertTrue(driver.prompt(payload("zero", false).inSession(id)).result().usage().promptTokensReported());
                var zero = driver.session(owner, query).contextUsage().lastRequest();
                assertEquals(0, zero.promptTokens());
                assertNull(zero.windowPercent());
                assertFalse(driver.prompt(payload("absent", true).inSession(id)).result().usage().promptTokensReported());
                assertNull(driver.session(owner, query).contextUsage().lastRequest());
            }
        }
    }

    @Test
    void failedSessionCommitPreservesProviderUsageAndLeavesHistoryRetryable() throws Exception {
        try (var endpoint = FakeOpenAiEndpoint.start((body, exchange) ->
                FakeOpenAiEndpoint.sse(exchange, completion("answer", 12, 3, "reasoning_content", "")))) {
            var config = new BlackBoxConfig(tempDir, endpoint.baseUrl());
            try (var driver = BlackBoxDriver.start(config)) {
                String owner = "module.blackbox";
                var session = driver.session(owner, new LLMSessionPayload(LLMSessionPayload.Action.CREATE, null, null));
                var folder = config.getLlmBasePath().resolve("cache").resolve(owner);
                var backup = folder.resolveSibling("original");
                Files.move(folder, backup);
                Files.createFile(folder);
                var request = payload("turn", false).inSession(session.sessionId());
                var failed = driver.prompt(request).result();
                assertEquals("LLM_SESSION_STORAGE_FAILED", failed.errorCode());
                assertEquals("answer", failed.text());
                assertEquals(15, failed.usage().totalTokens());
                var read = new LLMSessionPayload(LLMSessionPayload.Action.READ, session.sessionId(), null);
                assertTrue(driver.session(owner, read).messages().isEmpty());
                Files.delete(folder);
                Files.move(backup, folder);
                assertTrue(driver.prompt(request).result().isCompleted());
                assertEquals(2, driver.session(owner, read).messages().size());
            }
        }
    }

    @Test
    void bothModesReplayThinkingAndToolsAndOnlyTheOwnerCanReadSessionHistory() throws Exception {
        var profile = new LlmReasoningProfile(LlmReasoningWire.DEEPSEEK_THINKING, true, List.of("high"), 1);
        for (boolean managed : List.of(false, true)) {
            try (FakeOpenAiEndpoint endpoint = FakeOpenAiEndpoint.start((body, exchange) -> {
                var messages = body.getAsJsonArray("messages");
                String role = messages.get(messages.size() - 1).getAsJsonObject().get("role").getAsString();
                if (role.equals("tool")) {
                    FakeOpenAiEndpoint.sse(exchange, completion("done", 6, 1, "reasoning_content", ""));
                } else {
                    FakeOpenAiEndpoint.sse(exchange,
                            "data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"step\"}}]}",
                            "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"c1\","
                                    + "\"function\":{\"name\":\"count\",\"arguments\":\"{}\"}}]}}]}",
                            "data: [DONE]");
                }
            }); BlackBoxDriver driver = BlackBoxDriver.start(new BlackBoxConfig(tempDir, endpoint.baseUrl()).reasoning(profile))) {
                String owner = "module.blackbox";
                var tools = List.of(new LLMToolSpecPayload("count", "count", "{}"));
                String session = managed ? driver.session(owner,
                        new LLMSessionPayload(LLMSessionPayload.Action.CREATE, null, "system", tools)).sessionId() : null;
                var user = MessageItemPayload.user("count them");
                var first = driver.prompt(new LLMPromptRequestPayload("first", List.of(user), managed ? List.of() : tools, null,
                        managed, !managed, 64, 1, null, session));
                assertEquals("COMPLETED", first.result().status());
                assertEquals(managed ? "" : "step", first.result().thinkingContent());
                assertTrue(first.chunks().stream().allMatch(chunk -> chunk.thinkingContent().isEmpty()));
                if (managed) {
                    assertNull(driver.session(owner, new LLMSessionPayload(LLMSessionPayload.Action.CLOSE, session, null)).errorCode());
                    var restored = driver.session(owner, new LLMSessionPayload(LLMSessionPayload.Action.RESUME, session, null));
                    assertNull(restored.errorCode());
                    assertEquals("step", restored.messages().getLast().thinkingContent());
                }
                var tool = MessageItemPayload.toolResult("c1", "3");
                var next = managed ? List.of(tool) : List.of(user, first.result().assistantMessage(), tool);
                var second = driver.prompt(new LLMPromptRequestPayload("second", next, List.of(), null,
                        !managed, true, 64, 1, null, session));
                assertEquals("done", second.result().text());
                var firstTools = endpoint.requests().getFirst().getAsJsonArray("tools");
                assertEquals("count", firstTools.get(0).getAsJsonObject().getAsJsonObject("function").get("name").getAsString());
                assertEquals(managed ? firstTools : null, endpoint.requests().get(1).get("tools"));
                var messages = endpoint.requests().get(1).getAsJsonArray("messages");
                var assistant = messages.get(messages.size() - 2).getAsJsonObject();
                assertEquals("step", assistant.get("reasoning_content").getAsString());
                assertEquals("c1", assistant.getAsJsonArray("tool_calls").get(0).getAsJsonObject().get("id").getAsString());
                assertEquals("c1", messages.get(messages.size() - 1).getAsJsonObject().get("tool_call_id").getAsString());
                if (managed) {
                    var read = new LLMSessionPayload(LLMSessionPayload.Action.READ, session, null);
                    var history = driver.session(owner, read).messages();
                    assertEquals(List.of("system", "user", "assistant", "tool", "assistant"),
                            history.stream().map(MessageItemPayload::role).toList());
                    assertEquals("step", history.get(2).thinkingContent());
                    assertEquals("LLM_SESSION_NOT_FOUND", driver.session("module.other", read).errorCode());
                    driver.session(owner, new LLMSessionPayload(LLMSessionPayload.Action.CLOSE, session, null));
                    assertEquals(history, driver.session(owner, read).messages());
                }
            }
        }
    }

    @Test
    void aBlockingRequestReturnsTheProviderAnswerOverARealSocket() throws Exception {
        try (FakeOpenAiEndpoint endpoint = FakeOpenAiEndpoint.start((body, exchange) ->
                FakeOpenAiEndpoint.sse(exchange,
                        completion("Hello", 12, 3, "reasoning_content", "private thought")))) {
            try (BlackBoxDriver driver = BlackBoxDriver.start(new BlackBoxConfig(tempDir, endpoint.baseUrl()))) {
                BlackBoxDriver.Response response = driver.prompt(payload("req-blocking", false));

                assertEquals("COMPLETED", response.result().status());
                assertEquals("Hello", response.result().text());
                assertEquals("", response.result().thinkingContent(),
                        "a request that does not capture reasoning leaves the field empty");
                assertEquals(12, response.result().usage().promptTokens());
                assertEquals(3, response.result().usage().completionTokens());
                assertTrue(response.chunks().isEmpty(), "a blocking request publishes no chunks");
            }

            JsonObject sent = endpoint.onlyRequest();
            assertFalse(sent.get("stream").getAsBoolean());
            assertFalse(sent.has("stream_options"));
            assertEquals("user", sent.getAsJsonArray("messages").get(0).getAsJsonObject()
                    .get("role").getAsString());
            assertEquals("hello", sent.getAsJsonArray("messages").get(0).getAsJsonObject()
                    .get("content").getAsString());
        }
    }

    @Test
    void aStreamingRequestPublishesIndexedChunksAndOneTerminalFrame() throws Exception {
        try (FakeOpenAiEndpoint endpoint = FakeOpenAiEndpoint.start((body, exchange) ->
                FakeOpenAiEndpoint.sse(exchange,
                        "data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"think\"}}]}",
                        "data: {\"choices\":[{\"delta\":{\"content\":\"Hel\"}}]}",
                        "data: {\"choices\":[{\"delta\":{\"content\":\"lo\"}}]}",
                        "data: [DONE]"))) {
            try (BlackBoxDriver driver = BlackBoxDriver.start(new BlackBoxConfig(tempDir, endpoint.baseUrl()))) {
                BlackBoxDriver.Response response = driver.prompt(payload("req-stream", true, 0, true));

                assertEquals("COMPLETED", response.result().status());
                assertEquals("Hello", response.result().text());
                assertEquals("think", response.result().thinkingContent(), "reasoning travels separately");

                List<LLMPromptStreamChunkPayload> ordered = response.orderedChunks();
                assertEquals(3, ordered.size(), "thinking, one coalesced text chunk, terminal");
                assertEquals("think", ordered.get(0).thinkingContent());
                assertEquals("Hello", ordered.get(1).text(),
                        "the two provider deltas are coalesced into one text chunk");
                assertTrue(ordered.get(2).finished());
                assertEquals("COMPLETED", ordered.get(2).finishType());
                assertEquals(List.of(0, 1, 2), ordered.stream()
                        .map(LLMPromptStreamChunkPayload::index).toList(),
                        "indices are the caller's ordering contract");
            }
        }
    }

    @Test
    void reasoningTierAndWireShapeAreSentAsConfigured() throws Exception {
        LlmReasoningProfile deepSeek = new LlmReasoningProfile(
                LlmReasoningWire.DEEPSEEK_THINKING, true, List.of("low", "high", "max"), 1);
        try (FakeOpenAiEndpoint endpoint = FakeOpenAiEndpoint.start((body, exchange) ->
                FakeOpenAiEndpoint.sse(exchange, completion("ok", 5, 1, "reasoning_content", "hmm")))) {
            BlackBoxConfig config = new BlackBoxConfig(tempDir, endpoint.baseUrl())
                    .reasoning(deepSeek)
                    .wireCompat(new LlmWireCompat(false, LlmWireCompat.MaxTokensField.MAX_COMPLETION_TOKENS));
            try (BlackBoxDriver driver = BlackBoxDriver.start(config)) {
                driver.prompt(payload("req-wire", false, 3, true));
            }

            JsonObject sent = endpoint.onlyRequest();
            assertFalse(sent.has("stream_options"), "the entry asked for a gateway without stream_options");
            assertEquals(64, sent.get("max_completion_tokens").getAsInt());
            assertFalse(sent.has("max_tokens"));
            assertEquals("enabled", sent.getAsJsonObject("thinking").get("type").getAsString());
            assertEquals("max", sent.get("reasoning_effort").getAsString(),
                    "tier 2 of [none, low, high, max] names max");
        }
    }

    @Test
    void reasoningArrivesWhenAProviderUsesTheOtherSpelling() throws Exception {
        try (FakeOpenAiEndpoint endpoint = FakeOpenAiEndpoint.start((body, exchange) ->
                FakeOpenAiEndpoint.sse(exchange, completion("answer", 4, 2, "reasoning", "because")))) {
            try (BlackBoxDriver driver = BlackBoxDriver.start(new BlackBoxConfig(tempDir, endpoint.baseUrl()))) {
                LLMPromptResultPayload result = driver.prompt(payload("req-reasoning", false, 0, true)).result();

                assertEquals("answer", result.text());
                assertEquals("because", result.thinkingContent(),
                        "reasoning is also read from the plain 'reasoning' field");
            }
        }
    }

    @Test
    void tierZeroAsksForTheNonThinkingSlot() throws Exception {
        LlmReasoningProfile deepSeek = new LlmReasoningProfile(
                LlmReasoningWire.DEEPSEEK_THINKING, true, List.of("low", "high", "max"), 1);
        try (FakeOpenAiEndpoint endpoint = FakeOpenAiEndpoint.start((body, exchange) ->
                FakeOpenAiEndpoint.sse(exchange, completion("ok", 5, 1, "reasoning_content", "")))) {
            try (BlackBoxDriver driver = BlackBoxDriver.start(
                    new BlackBoxConfig(tempDir, endpoint.baseUrl()).reasoning(deepSeek))) {
                driver.prompt(payload("req-tier-0", false, 0, false));
            }

            JsonObject sent = endpoint.onlyRequest();
            assertEquals("disabled", sent.getAsJsonObject("thinking").get("type").getAsString());
            assertFalse(sent.has("reasoning_effort"), "the non-thinking slot sends no effort name");
        }
    }

    @Test
    void anExplicitTierRejectionEndsTheRequestWithoutResending() throws Exception {
        var profile = new LlmReasoningProfile(LlmReasoningWire.OPENAI_EFFORT, true, List.of("high"), 0);
        String error = "{\"error\":{\"param\":\"reasoning_effort\",\"code\":\"unsupported_value\"}}";
        for (boolean stream : List.of(false, true)) {
            try (FakeOpenAiEndpoint endpoint = FakeOpenAiEndpoint.start((body, exchange) -> {
                if (stream) {
                    FakeOpenAiEndpoint.sse(exchange, "data: {\"choices\":[{\"delta\":{\"content\":\"partial\"}}]}",
                            "data: " + error, "data: [DONE]");
                } else {
                    FakeOpenAiEndpoint.json(exchange, 400, error);
                }
            }); BlackBoxDriver driver = BlackBoxDriver.start(new BlackBoxConfig(tempDir, endpoint.baseUrl())
                    .reasoning(profile))) {
                var response = driver.prompt(payload("rejected", stream, stream ? 1 : 0, false));
                assertEquals("FAILED", response.result().status());
                assertEquals("LLM_REASONING_TIER_UNSUPPORTED", response.result().errorCode());
                assertTrue(response.result().errorMessage().contains("model=test-model tier=" + (stream ? "high" : "off")));
                assertEquals(stream ? "partial" : "", response.result().text());
                assertEquals(stream ? "high" : "none", endpoint.onlyRequest().get("reasoning_effort").getAsString());
                if (stream) {
                    assertEquals("FAILED", response.orderedChunks().getLast().finishType());
                }
            }
        }
    }

    @Test
    void aGatewayCanRejectTheOffSwitchInAJsonEnvelopeWithHttpOk() throws Exception {
        var profile = new LlmReasoningProfile(LlmReasoningWire.DEEPSEEK_THINKING, true, List.of("high"), 0);
        try (FakeOpenAiEndpoint endpoint = FakeOpenAiEndpoint.start((body, exchange) -> FakeOpenAiEndpoint.json(
                exchange, 200, "{\"error\":{\"message\":\"thinking.type is not supported\"}}"));
             BlackBoxDriver driver = BlackBoxDriver.start(new BlackBoxConfig(tempDir, endpoint.baseUrl())
                     .reasoning(profile))) {
            var result = driver.prompt(payload("gateway-error", false, 0, false)).result();
            assertEquals("LLM_REASONING_TIER_UNSUPPORTED", result.errorCode());
            assertTrue(result.errorMessage().contains("tier=off"));
            assertFalse(endpoint.onlyRequest().has("reasoning_effort"));
        }
    }

    @Test
    void unrelatedErrorsKeepTheirOriginalStatusEvenWhenTiersWereRequested() throws Exception {
        var profile = new LlmReasoningProfile(LlmReasoningWire.OPENAI_EFFORT, true, List.of(), 0);
        for (int status : List.of(400, 401, 429)) {
            String param = status == 400 ? "temperature" : "reasoning_effort";
            try (FakeOpenAiEndpoint endpoint = FakeOpenAiEndpoint.start((body, exchange) ->
                    FakeOpenAiEndpoint.json(exchange, status, "{\"error\":{\"code\":\"unsupported_value\",\"param\":\""
                            + param + "\"}}"));
                 BlackBoxDriver driver = BlackBoxDriver.start(new BlackBoxConfig(tempDir, endpoint.baseUrl())
                         .reasoning(profile))) {
                var failure = driver.prompt(payload("failure", false)).result();
                assertEquals("LLM_INFERENCE_FAILED", failure.errorCode());
                assertTrue(failure.errorMessage().contains("status=" + status));
                endpoint.onlyRequest();
            }
        }
    }

    @Test
    void aProviderErrorBecomesAFailedResultWithItsStatus() throws Exception {
        try (FakeOpenAiEndpoint endpoint = FakeOpenAiEndpoint.start((body, exchange) ->
                FakeOpenAiEndpoint.json(exchange, 401, "{\"error\":{\"message\":\"bad key\"}}"))) {
            try (BlackBoxDriver driver = BlackBoxDriver.start(new BlackBoxConfig(tempDir, endpoint.baseUrl()))) {
                LLMPromptResultPayload result = driver.prompt(payload("req-401", false)).result();

                assertEquals("FAILED", result.status());
                assertEquals("LLM_INFERENCE_FAILED", result.errorCode());
                assertTrue(result.errorMessage().contains("401"), result.errorMessage());
                assertTrue(result.text().isEmpty());
            }
        }
    }

    @Test
    void aServerErrorBecomesAFailedResult() throws Exception {
        try (FakeOpenAiEndpoint endpoint = FakeOpenAiEndpoint.start((body, exchange) ->
                FakeOpenAiEndpoint.json(exchange, 503, "{\"error\":{\"message\":\"busy\"}}"))) {
            try (BlackBoxDriver driver = BlackBoxDriver.start(new BlackBoxConfig(tempDir, endpoint.baseUrl()))) {
                LLMPromptResultPayload result = driver.prompt(payload("req-503", false)).result();

                assertEquals("FAILED", result.status());
                assertEquals("LLM_INFERENCE_FAILED", result.errorCode());
                assertTrue(result.errorMessage().contains("503"), result.errorMessage());
            }
        }
    }

    @Test
    void malformedFramesAreSkippedWithoutFailingTheStream() throws Exception {
        try (FakeOpenAiEndpoint endpoint = FakeOpenAiEndpoint.start((body, exchange) ->
                FakeOpenAiEndpoint.sse(exchange,
                        "data: {not json",
                        ": keep-alive",
                        "event: message",
                        "data: {\"choices\":[{\"delta\":{\"content\":\"ok\"}}]}",
                        "data: [DONE]"))) {
            try (BlackBoxDriver driver = BlackBoxDriver.start(new BlackBoxConfig(tempDir, endpoint.baseUrl()))) {
                LLMPromptResultPayload result = driver.prompt(payload("req-malformed", false)).result();

                assertEquals("ok", result.text());
                assertEquals("COMPLETED", result.status());
            }
        }
    }

    @Test
    void aStreamWithoutATerminalSignalFailsAndLeavesHistoryUnchanged() throws Exception {
        try (FakeOpenAiEndpoint endpoint = FakeOpenAiEndpoint.start((body, exchange) ->
                FakeOpenAiEndpoint.sse(exchange,
                        "data: {\"choices\":[{\"delta\":{\"content\":\"done-by-eof\"}}]}"))) {
            try (BlackBoxDriver driver = BlackBoxDriver.start(new BlackBoxConfig(tempDir, endpoint.baseUrl()))) {
                var session = driver.session("module.blackbox", new LLMSessionPayload(LLMSessionPayload.Action.CREATE, null, null));
                LLMPromptResultPayload result = driver.prompt(payload("req-eof", true).inSession(session.sessionId())).result();

                assertEquals("done-by-eof", result.text());
                assertEquals("FAILED", result.status());
                assertTrue(driver.session("module.blackbox", new LLMSessionPayload(LLMSessionPayload.Action.READ, session.sessionId(), null)).messages().isEmpty());
            }
        }
    }

    @Test
    void aFilteredAnswerIsReportedAsAFailure() throws Exception {
        try (FakeOpenAiEndpoint endpoint = FakeOpenAiEndpoint.start((body, exchange) ->
                FakeOpenAiEndpoint.sse(exchange,
                        "data: {\"choices\":[{\"delta\":{\"content\":\"par\"}}]}",
                        "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"content_filter\"}]}",
                        "data: [DONE]"))) {
            try (BlackBoxDriver driver = BlackBoxDriver.start(new BlackBoxConfig(tempDir, endpoint.baseUrl()))) {
                LLMPromptResultPayload result = driver.prompt(payload("req-filter", false)).result();

                assertEquals("FAILED", result.status());
                assertEquals("LLM_INFERENCE_FAILED", result.errorCode());
                assertTrue(result.errorMessage().contains("REMOTE_LLM_CONTENT_FILTERED"),
                        result.errorMessage());
            }
        }
    }

    @Test
    void aSilentStreamIsStoppedByTheRequestDeadline() throws Exception {
        try (FakeOpenAiEndpoint endpoint = FakeOpenAiEndpoint.start((body, exchange) -> {
            FakeOpenAiEndpoint.beginSse(exchange);
            // The client clamps a configured timeout to at least five seconds; stay silent past that.
            Thread.sleep(6_000L);
        })) {
            try (BlackBoxDriver driver = BlackBoxDriver.start(
                    new BlackBoxConfig(tempDir, endpoint.baseUrl()).requestTimeoutSeconds(1))) {
                LLMPromptResultPayload result = driver.prompt(payload("req-stall", false)).result();

                assertEquals("FAILED", result.status());
                assertTrue(result.errorMessage().contains("REMOTE_LLM_STREAM_TIMEOUT"),
                        result.errorMessage());
            }
        }
    }

    @Test
    void anEmptyMessageListIsRejectedBeforeAnySocketIsOpened() throws Exception {
        try (FakeOpenAiEndpoint endpoint = FakeOpenAiEndpoint.start((body, exchange) ->
                FakeOpenAiEndpoint.sse(exchange, "data: [DONE]"))) {
            try (BlackBoxDriver driver = BlackBoxDriver.start(new BlackBoxConfig(tempDir, endpoint.baseUrl()))) {
                LLMPromptRequestPayload empty = new LLMPromptRequestPayload(
                        "req-empty", List.of(), false, false, 0,
                        LLMPromptRequestPayload.SamplingPayload.empty());

                LLMPromptResultPayload result = driver.prompt(empty).result();

                assertEquals("FAILED", result.status());
                assertEquals("LLM_EMPTY_MESSAGES", result.errorCode());
                assertTrue(endpoint.requests().isEmpty(), "the provider is never called for a refused request");
            }
        }
    }

    @Test
    void usageIsRecordedAndTheCacheSplitIsDerivedFromTheNestedShape() throws Exception {
        try (FakeOpenAiEndpoint endpoint = FakeOpenAiEndpoint.start((body, exchange) ->
                FakeOpenAiEndpoint.sse(exchange,
                        "data: {\"choices\":[{\"delta\":{\"content\":\"hi\"}}]}",
                        "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":20,\"completion_tokens\":2,"
                                + "\"prompt_tokens_details\":{\"cached_tokens\":8}}}",
                        "data: [DONE]"))) {
            try (BlackBoxDriver driver = BlackBoxDriver.start(new BlackBoxConfig(tempDir, endpoint.baseUrl()))) {
                driver.prompt(payload("req-usage", false));

                var total = driver.moduleService().usageSnapshot().total();
                assertEquals(1, total.requests());
                assertEquals(20, total.inputTokens());
                assertEquals(8, total.cacheHitInputTokens());
                assertEquals(12, total.cacheMissInputTokens(), "the rest of the prompt is the miss");
                assertEquals(1, total.cacheReportedRequests());
                assertEquals(2, total.outputTokens());
            }
        }
    }

    @Test
    void aBlockingRequestCanAlsoBeCancelledMidFlight() throws Exception {
        try (FakeOpenAiEndpoint endpoint = FakeOpenAiEndpoint.start((body, exchange) -> {
            FakeOpenAiEndpoint.beginSse(exchange);
            FakeOpenAiEndpoint.write(exchange, "data: {\"choices\":[{\"delta\":{\"content\":\"Hel\"}}]}\n\n");
            Thread.sleep(5_000L);
        })) {
            try (BlackBoxDriver driver = BlackBoxDriver.start(new BlackBoxConfig(tempDir, endpoint.baseUrl()))) {
                BlackBoxDriver.Pending pending = driver.promptAsync(payload("req-cancel-blocking", false));
                for (int i = 0; i < 200 && endpoint.requests().isEmpty(); i++) {
                    Thread.sleep(10L);
                }
                assertFalse(endpoint.requests().isEmpty(), "the blocking request must reach the provider");

                driver.cancel(pending.request());
                assertEquals("CANCELLED", driver.await(pending).result().status());
            }
        }
    }

    @Test
    void aBurstOfTokensIsBatchedBelowTheProtocolRateLimit() throws Exception {
        int frames = 400;
        try (FakeOpenAiEndpoint endpoint = FakeOpenAiEndpoint.start((body, exchange) -> {
            FakeOpenAiEndpoint.beginSse(exchange);
            for (int index = 0; index < frames; index++) {
                FakeOpenAiEndpoint.write(exchange,
                        "data: {\"choices\":[{\"delta\":{\"content\":\"x\"}}]}\n\n");
            }
            FakeOpenAiEndpoint.write(exchange, "data: [DONE]\n\n");
        })) {
            try (BlackBoxDriver driver = BlackBoxDriver.start(new BlackBoxConfig(tempDir, endpoint.baseUrl()))) {
                BlackBoxDriver.Response response;
                try {
                    response = driver.prompt(payload("req-long", true, 0, false));
                } catch (AssertionError failure) {
                    throw new AssertionError(failure.getMessage() + "\n" + driver.diagnostics(), failure);
                }

                assertEquals(frames, response.result().text().length(), "no token is lost");
                assertTrue(response.chunks().size() < frames / 4,
                        "a burst is coalesced into a handful of envelopes, got " + response.chunks().size());
                var ordered = response.orderedChunks();
                assertTrue(ordered.get(ordered.size() - 1).finished());
                assertEquals(ordered.size() - 1, ordered.get(ordered.size() - 1).index());
                for (int index = 0; index < ordered.size(); index++) {
                    assertEquals(index, ordered.get(index).index(), "indices stay contiguous");
                }
            }
        }
    }

    @Test
    void aCancelEnvelopeStopsAnInFlightStream() throws Exception {
        try (FakeOpenAiEndpoint endpoint = FakeOpenAiEndpoint.start((body, exchange) -> {
            FakeOpenAiEndpoint.beginSse(exchange);
            FakeOpenAiEndpoint.write(exchange, "data: {\"choices\":[{\"delta\":{\"content\":\"Hel\"}}]}\n\n");
            Thread.sleep(5_000L);
        })) {
            try (BlackBoxDriver driver = BlackBoxDriver.start(new BlackBoxConfig(tempDir, endpoint.baseUrl()))) {
                String id = driver.session("module.blackbox",
                        new LLMSessionPayload(LLMSessionPayload.Action.CREATE, null, null)).sessionId();
                var read = new LLMSessionPayload(LLMSessionPayload.Action.READ, id, null);
                BlackBoxDriver.Pending pending = driver.promptAsync(payload("req-cancel", true, 0, false).inSession(id));
                for (int i = 0; i < 200 && pending.chunks().isEmpty(); i++) {
                    Thread.sleep(10L);
                }
                assertFalse(pending.chunks().isEmpty(), "the stream must have started before it is cancelled");

                var busy = driver.prompt(payload("overlap", true).inSession(id));
                assertEquals("LLM_SESSION_BUSY", busy.result().errorCode());
                assertEquals("FAILED", busy.orderedChunks().getLast().finishType());
                assertTrue(driver.session("module.blackbox", read).messages().isEmpty());
                driver.cancel(pending.request());
                BlackBoxDriver.Response response = driver.await(pending);

                assertEquals("CANCELLED", response.result().status());
                assertTrue(driver.session("module.blackbox", read).messages().isEmpty());
                LLMPromptStreamChunkPayload terminal = response.orderedChunks()
                        .get(response.orderedChunks().size() - 1);
                assertTrue(terminal.finished());
                assertEquals("CANCELLED", terminal.finishType());
            }
        }
    }

    @Test
    void anOutOfRangeTierIsClampedToTheTopOfTheLadder() throws Exception {
        LlmReasoningProfile deepSeek = new LlmReasoningProfile(
                LlmReasoningWire.DEEPSEEK_THINKING, true, List.of("low", "high", "max"), 1);
        try (FakeOpenAiEndpoint endpoint = FakeOpenAiEndpoint.start((body, exchange) ->
                FakeOpenAiEndpoint.sse(exchange, completion("ok", 5, 1, "reasoning_content", "")))) {
            try (BlackBoxDriver driver = BlackBoxDriver.start(
                    new BlackBoxConfig(tempDir, endpoint.baseUrl()).reasoning(deepSeek))) {
                driver.prompt(payload("req-tier-99", false, 99, false));
            }

            assertEquals("max", endpoint.onlyRequest().get("reasoning_effort").getAsString());
        }
    }

    @Test
    void anEmptyProviderAnswerCompletesWithEmptyText() throws Exception {
        try (FakeOpenAiEndpoint endpoint = FakeOpenAiEndpoint.start((body, exchange) ->
                FakeOpenAiEndpoint.sse(exchange, "data: [DONE]"))) {
            try (BlackBoxDriver driver = BlackBoxDriver.start(new BlackBoxConfig(tempDir, endpoint.baseUrl()))) {
                LLMPromptResultPayload result = driver.prompt(payload("req-empty-answer", false)).result();

                assertEquals("COMPLETED", result.status());
                assertTrue(result.text().isEmpty());
            }
        }
    }

    @Test
    void twoRequestsShareTheClientAndAccumulateUsage() throws Exception {
        try (FakeOpenAiEndpoint endpoint = FakeOpenAiEndpoint.start((body, exchange) ->
                FakeOpenAiEndpoint.sse(exchange, completion("hi", 3, 1, "reasoning_content", "")))) {
            try (BlackBoxDriver driver = BlackBoxDriver.start(new BlackBoxConfig(tempDir, endpoint.baseUrl()))) {
                driver.prompt(payload("req-first", false));
                driver.prompt(payload("req-second", true, 0, true));

                assertEquals(2, driver.moduleService().usageSnapshot().total().requests());
                assertEquals(2, endpoint.requests().size());
            }
        }
    }

    /**
     * A provider that stops at its completion cap answered, but not in full. The contract has to say
     * so, otherwise a caller that needs a whole answer cannot tell the two apart.
     */
    @Test
    void anAnswerStoppedAtTheCompletionCapIsMarkedTruncated() throws Exception {
        try (FakeOpenAiEndpoint endpoint = FakeOpenAiEndpoint.start((body, exchange) ->
                FakeOpenAiEndpoint.sse(exchange,
                        "data: {\"choices\":[{\"delta\":{\"content\":\"half\"},\"finish_reason\":\"length\"}]}",
                        "data: [DONE]"))) {
            try (BlackBoxDriver driver = BlackBoxDriver.start(new BlackBoxConfig(tempDir, endpoint.baseUrl()))) {
                BlackBoxDriver.Response response = driver.prompt(payload("req-truncated", false));

                assertEquals("COMPLETED", response.result().status(), "a capped answer is still an answer");
                assertEquals("half", response.result().text(), "what arrived is handed on");
                assertTrue(response.result().truncated(), "the result has to carry the fact that it was cut");
            }
        }
    }

    @Test
    void aStreamedAnswerStoppedAtTheCompletionCapIsMarkedTruncatedToo() throws Exception {
        try (FakeOpenAiEndpoint endpoint = FakeOpenAiEndpoint.start((body, exchange) ->
                FakeOpenAiEndpoint.sse(exchange,
                        "data: {\"choices\":[{\"delta\":{\"content\":\"half\"}}]}",
                        "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"length\"}]}",
                        "data: [DONE]"))) {
            try (BlackBoxDriver driver = BlackBoxDriver.start(new BlackBoxConfig(tempDir, endpoint.baseUrl()))) {
                BlackBoxDriver.Response response = driver.prompt(payload("req-truncated-stream", true));

                assertEquals("COMPLETED", response.result().status());
                assertEquals("half", response.result().text());
                assertTrue(response.result().truncated(), "the streamed path reports the same fact");
            }
        }
    }

    /**
     * A model turn that asks for a tool is not an failure and not an answer: the structured request
     * has to reach the caller, and the catalogue the caller offered has to reach the provider.
     */
    @Test
    void aToolCallReachesTheCallerAsAStructuredRequest() throws Exception {
        try (FakeOpenAiEndpoint endpoint = FakeOpenAiEndpoint.start((body, exchange) ->
                FakeOpenAiEndpoint.sse(exchange,
                        "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_1\","
                                + "\"type\":\"function\",\"function\":{\"name\":\"block.place\","
                                + "\"arguments\":\"{\\\"x\\\":1}\"}}]}}]}",
                        "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"tool_calls\"}]}",
                        "data: [DONE]"))) {
            try (BlackBoxDriver driver = BlackBoxDriver.start(new BlackBoxConfig(tempDir, endpoint.baseUrl()))) {
                BlackBoxDriver.Response response = driver.prompt(toolPayload("req-tool", false));

                assertEquals("COMPLETED", response.result().status());
                assertEquals("", response.result().text(), "a tool-only answer has no visible text");
                assertEquals(1, response.result().toolCalls().size());
                assertEquals("call_1", response.result().toolCalls().get(0).id());
                assertEquals("block.place", response.result().toolCalls().get(0).name());
                assertEquals("{\"x\":1}", response.result().toolCalls().get(0).argumentsJson());
            }

            JsonObject sent = endpoint.onlyRequest();
            assertEquals(1, sent.getAsJsonArray("tools").size());
            assertEquals("block.place", sent.getAsJsonArray("tools").get(0).getAsJsonObject()
                    .getAsJsonObject("function").get("name").getAsString());
        }
    }

    @Test
    void aStreamedToolCallIsJoinedBeforeItReachesTheCaller() throws Exception {
        try (FakeOpenAiEndpoint endpoint = FakeOpenAiEndpoint.start((body, exchange) ->
                FakeOpenAiEndpoint.sse(exchange,
                        "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_2\","
                                + "\"function\":{\"name\":\"block.place\",\"arguments\":\"{\\\"x\\\":\"}}]}}]}",
                        "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,"
                                + "\"function\":{\"arguments\":\"2}\"}}]}}]}",
                        "data: [DONE]"))) {
            try (BlackBoxDriver driver = BlackBoxDriver.start(new BlackBoxConfig(tempDir, endpoint.baseUrl()))) {
                BlackBoxDriver.Response response = driver.prompt(toolPayload("req-tool-stream", true));

                assertEquals("COMPLETED", response.result().status());
                assertEquals("{\"x\":2}", response.result().toolCalls().get(0).argumentsJson());
            }
        }
    }

    @Test
    void anExplicitlyRejectedOptionalFieldIsNegotiatedOnce() throws Exception {
        try (var endpoint = FakeOpenAiEndpoint.start((body, exchange) -> {
            if (body.has("stream_options")) {
                FakeOpenAiEndpoint.json(exchange, 400, """
                        {"error":{"code":"unsupported_parameter","param":"stream_options"}}
                        """);
            } else {
                FakeOpenAiEndpoint.json(exchange, 200, """
                        {"choices":[{"message":{"role":"assistant","content":"ok"},"finish_reason":"stop"}]}
                        """);
            }
        }); var driver = BlackBoxDriver.start(new BlackBoxConfig(tempDir, endpoint.baseUrl()))) {
            assertEquals("ok", driver.prompt(payload("first", true)).result().text());
            assertEquals("ok", driver.prompt(payload("second", true)).result().text());
            assertEquals(3, endpoint.requests().size());
            assertTrue(endpoint.requests().getFirst().has("stream_options"));
            assertFalse(endpoint.requests().getLast().has("stream_options"));
        }
    }

    private LLMPromptRequestPayload toolPayload(String requestId, boolean stream) {
        return new LLMPromptRequestPayload(
                requestId,
                List.of(LLMPromptRequestPayload.MessageItemPayload.user("place a block at 1,2,3")),
                List.of(LLMToolSpecPayload.noArguments("block.place", "place a block")),
                "auto",
                stream,
                false,
                64,
                null,
                LLMPromptRequestPayload.SamplingPayload.empty()
        );
    }

    private static String[] completion(String content, int promptTokens, int completionTokens,
                                       String thinkingField, String thinking) {
        List<String> frames = FakeOpenAiEndpoint.completion(content, promptTokens, completionTokens,
                thinkingField, thinking);
        return frames.toArray(String[]::new);
    }

    private LLMPromptRequestPayload payload(String requestId, boolean stream) {
        return payload(requestId, stream, 0, false);
    }

    private LLMPromptRequestPayload payload(String requestId, boolean stream, int reasoningTier,
                                            boolean captureThinking) {
        return new LLMPromptRequestPayload(
                requestId,
                List.of(LLMPromptRequestPayload.MessageItemPayload.user("hello")),
                stream,
                captureThinking,
                64,
                reasoningTier,
                LLMPromptRequestPayload.SamplingPayload.empty()
        );
    }
}
