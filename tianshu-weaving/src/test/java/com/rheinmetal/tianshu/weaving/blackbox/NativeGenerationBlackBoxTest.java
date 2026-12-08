package com.rheinmetal.tianshu.weaving.blackbox;

import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.weaving.contract.*;
import com.rheinmetal.tianshu.weaving.contract.LLMPromptRequestPayload.MessageItemPayload;
import com.rheinmetal.tianshu.weaving.settings.LlmWireCompat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import java.nio.file.Path;
import java.util.List;
import static java.util.stream.Collectors.joining;
import static org.junit.jupiter.api.Assertions.*;

class NativeGenerationBlackBoxTest {
    @TempDir Path root;
    private static final String RESPONSES = """
            {"status":"completed","output":[{"type":"reasoning","id":"rs_1","summary":[{"type":"summary_text","text":"hint"}],
              "encrypted_content":"opaque"},{"type":"function_call","call_id":"c1","name":"lookup","arguments":"{}"}],
              "usage":{"input_tokens":9,"output_tokens":3,"input_tokens_details":{"cached_tokens":4}}}
            """;
    private static final String GEMINI = """
            {"candidates":[{"content":{"role":"model","parts":[{"text":"hint","thought":true,"thoughtSignature":"signed-text"},
              {"functionCall":{"name":"lookup","args":{}},"thoughtSignature":"opaque"}]},"finishReason":"STOP"}],
              "usageMetadata":{"promptTokenCount":9,"totalTokenCount":12,"cachedContentTokenCount":4}}
            """;

    @Test
    void invalidSchemaIsRejectedBeforeSendingAcrossAllProtocols() throws Exception {
        for (var style : LlmWireCompat.ApiStyle.values()) {
            try (var endpoint = FakeOpenAiEndpoint.start((body, exchange) -> FakeOpenAiEndpoint.json(exchange, 500, "{}"));
                 var driver = BlackBoxDriver.start(new BlackBoxConfig(root, endpoint.baseUrl())
                         .wireCompat(new LlmWireCompat(true, LlmWireCompat.MaxTokensField.MAX_TOKENS, style)))) {
                for (boolean stream : List.of(false, true)) {
                    var request = new LLMPromptRequestPayload("bad", List.of(MessageItemPayload.user("ask")), List.of(),
                            null, stream, false, 0, null, null, null, new LLMResponseFormat("test", stream ? "[]" : "{unquoted:true}", false));
                    assertEquals("LLM_INVALID_RESPONSE_FORMAT", driver.prompt(request).result().errorCode());
                }
                var malformed = new MessageItemPayload("user", "", "", List.of(), "", null, List.of(
                        new LLMContentPart(null, null, null, null, null, null)));
                var invalid = new LLMPromptRequestPayload("media", List.of(malformed), List.of(), null, false, false, 0, null, null);
                assertEquals("LLM_INVALID_CONTENT_PART", driver.prompt(invalid).result().errorCode());
                assertTrue(endpoint.requests().isEmpty());
            }
        }
    }

    @Test
    void providerFailuresKeepTheirCauseAcrossStreamingAndJson() throws Exception {
        for (var style : List.of(LlmWireCompat.ApiStyle.RESPONSES, LlmWireCompat.ApiStyle.GEMINI)) {
            boolean gemini = style == LlmWireCompat.ApiStyle.GEMINI;
            String error = gemini
                    ? "{\"promptFeedback\":{\"blockReason\":\"SAFETY\",\"blockReasonMessage\":\"detail sk-black-box\"}}"
                    : "{\"status\":\"failed\",\"error\":{\"code\":\"busy\",\"message\":\"detail sk-black-box\"}}";
            try (var endpoint = FakeOpenAiEndpoint.start((body, exchange) -> {
                boolean stream = gemini ? exchange.getRequestURI().getQuery() != null : body.get("stream").getAsBoolean();
                if (stream) FakeOpenAiEndpoint.sse(exchange, "data: " + (gemini ? error :
                        "{\"type\":\"response.failed\",\"response\":" + error + "}"));
                else FakeOpenAiEndpoint.json(exchange, 200, error);
            }); var driver = BlackBoxDriver.start(new BlackBoxConfig(root, endpoint.baseUrl())
                    .wireCompat(new LlmWireCompat(true, LlmWireCompat.MaxTokensField.MAX_TOKENS, style)))) {
                for (boolean stream : List.of(false, true)) {
                    var result = driver.prompt(simpleRequest(stream)).result();
                    assertEquals("LLM_INFERENCE_FAILED", result.errorCode());
                    assertTrue(result.errorMessage().contains(gemini ? "SAFETY" : "busy"), result::errorMessage);
                    assertTrue(result.errorMessage().contains("detail"));
                    assertFalse(result.errorMessage().contains("sk-black-box"));
                }
            }
        }
    }

    @Test
    void responsesRequireATerminalObjectAndAnOutputArray() throws Exception {
        try (var endpoint = FakeOpenAiEndpoint.start((body, exchange) -> {
            if (body.get("stream").getAsBoolean()) {
                FakeOpenAiEndpoint.sse(exchange, "data: {\"type\":\"response.completed\"}");
            } else FakeOpenAiEndpoint.json(exchange, 200, "{\"status\":\"completed\"}");
        }); var driver = BlackBoxDriver.start(new BlackBoxConfig(root, endpoint.baseUrl())
                .wireCompat(new LlmWireCompat(true, LlmWireCompat.MaxTokensField.MAX_TOKENS, LlmWireCompat.ApiStyle.RESPONSES)))) {
            for (boolean stream : List.of(false, true)) {
                var result = driver.prompt(simpleRequest(stream)).result();
                assertEquals("LLM_INFERENCE_FAILED", result.errorCode());
                assertTrue(result.errorMessage().contains("REMOTE_LLM_INVALID_RESPONSE " + (stream ? "response" : "output")));
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void geminiRejectsAnUnmatchedToolResultBeforeSending(boolean stream) throws Exception {
        try (var endpoint = FakeOpenAiEndpoint.start((body, exchange) -> FakeOpenAiEndpoint.json(exchange, 200, GEMINI));
             var driver = BlackBoxDriver.start(new BlackBoxConfig(root, endpoint.baseUrl())
                     .wireCompat(new LlmWireCompat(true, LlmWireCompat.MaxTokensField.MAX_TOKENS, LlmWireCompat.ApiStyle.GEMINI)))) {
            var history = List.of(MessageItemPayload.user("ask"),
                    MessageItemPayload.assistantToolCalls("", List.of(new LLMToolCallPayload("known", "lookup", "{}"))),
                    MessageItemPayload.toolResult("unknown", "42"));
            var request = new LLMPromptRequestPayload("bad-tool", history, List.of(), null, stream, false, 0, null, null);
            var response = driver.prompt(request);
            assertEquals("LLM_UNKNOWN_TOOL_CALL", response.result().errorCode());
            if (stream) assertEquals("FAILED", response.orderedChunks().getLast().finishType());
            assertTrue(endpoint.requests().isEmpty());

            var valid = List.of(history.getFirst(), history.get(1), MessageItemPayload.toolResult("known", "42"));
            var retry = new LLMPromptRequestPayload("valid-tool", valid, List.of(), null, stream, false, 0, null, null);
            assertTrue(driver.prompt(retry).result().isCompleted());
            var turns = endpoint.onlyRequest().getAsJsonArray("contents");
            var function = turns.get(2).getAsJsonObject().getAsJsonArray("parts")
                    .get(0).getAsJsonObject().getAsJsonObject("functionResponse");
            assertEquals("lookup", function.get("name").getAsString());
            assertEquals("known", function.get("id").getAsString());
            assertEquals("42", function.getAsJsonObject("response").get("output").getAsString());
        }
    }

    @ParameterizedTest
    @CsvSource({"abcd!,1234!,true", "wrong,1234!,false", "abcd!,wrong,false"})
    void responsesReconcileInterleavedTextAndThinkingWithTheTerminalOutput(
            String finalText, String finalThinking, boolean consistent) throws Exception {
        String terminal = """
                {"type":"response.completed","response":{"status":"completed","output":[
                {"type":"reasoning","summary":[{"type":"summary_text","text":"%s"}]},
                {"type":"message","content":[{"type":"output_text","text":"%s"}]}]}}
                """.formatted(finalThinking, finalText).replace("\n", "");
        try (var endpoint = FakeOpenAiEndpoint.start((body, exchange) -> FakeOpenAiEndpoint.sse(exchange,
                "data: {\"type\":\"response.output_text.delta\",\"delta\":\"ab\"}",
                "data: {\"type\":\"response.reasoning_summary_text.delta\",\"delta\":\"12\"}",
                "data: {\"type\":\"response.output_text.delta\",\"delta\":\"cd\"}",
                "data: {\"type\":\"response.reasoning_summary_text.delta\",\"delta\":\"34\"}",
                "data: " + terminal));
             var driver = BlackBoxDriver.start(new BlackBoxConfig(root, endpoint.baseUrl())
                     .wireCompat(new LlmWireCompat(true, LlmWireCompat.MaxTokensField.MAX_TOKENS, LlmWireCompat.ApiStyle.RESPONSES)))) {
            var request = new LLMPromptRequestPayload("deltas", List.of(MessageItemPayload.user("ask")),
                    List.of(), null, true, true, 0, null, null);
            var response = driver.prompt(request);
            var chunks = response.orderedChunks();
            var end = chunks.getLast();
            assertEquals(1, chunks.stream().filter(LLMPromptStreamChunkPayload::finished).count());
            assertTrue(end.finished());
            assertEquals("", end.text());
            assertEquals("", end.thinkingContent());
            assertEquals(response.result().status(), end.finishType());
            if (consistent) {
                assertTrue(response.result().isCompleted(), response.result()::errorMessage);
                assertEquals(finalText, response.result().text());
                assertEquals(finalThinking, response.result().thinkingContent());
                assertEquals(finalText, chunks.stream().map(LLMPromptStreamChunkPayload::text).collect(joining()));
                assertEquals(finalThinking, chunks.stream().map(LLMPromptStreamChunkPayload::thinkingContent).collect(joining()));
            } else {
                assertEquals("LLM_INFERENCE_FAILED", response.result().errorCode());
                assertTrue(response.result().errorMessage().contains("REMOTE_LLM_INCONSISTENT_RESPONSE"));
            }
        }
    }

    @Test
    void byteLimitAcceptsAnExactResponseAndRejectsOversizeJsonAndSse() throws Exception {
        var exact = RESPONSES.strip().replace("\n", "");
        var limit = exact.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        for (boolean extra : List.of(false, true)) {
            try (var endpoint = FakeOpenAiEndpoint.start((body, exchange) -> {
                if (body.get("stream").getAsBoolean()) {
                    FakeOpenAiEndpoint.sse(exchange, "data: " + "x".repeat(limit));
                } else FakeOpenAiEndpoint.json(exchange, 200, extra ? exact + " " : exact);
            }); var driver = BlackBoxDriver.start(new BlackBoxConfig(root, endpoint.baseUrl()).responseLimit(limit)
                    .wireCompat(new LlmWireCompat(true, LlmWireCompat.MaxTokensField.MAX_TOKENS, LlmWireCompat.ApiStyle.RESPONSES)))) {
                var json = driver.prompt(simpleRequest(false)).result();
                if (extra) assertTrue(json.errorMessage().contains("REMOTE_LLM_RESPONSE_TOO_LARGE"), json::errorMessage);
                else assertTrue(json.isCompleted(), json::errorMessage);
                assertTrue(driver.prompt(simpleRequest(true)).result().errorMessage().contains("REMOTE_LLM_RESPONSE_TOO_LARGE"));
            }
        }
    }

    private static LLMPromptRequestPayload simpleRequest(boolean stream) {
        return new LLMPromptRequestPayload("req", List.of(MessageItemPayload.user("ask")), List.of(),
                null, stream, false, 0, null, null);
    }

    @Test
    void nativeProtocolsRoundTripSignedToolsAfterReopeningTheSession() throws Exception {
        for (var style : List.of(LlmWireCompat.ApiStyle.RESPONSES, LlmWireCompat.ApiStyle.GEMINI)) {
            boolean gemini = style == LlmWireCompat.ApiStyle.GEMINI;
            for (boolean streaming : List.of(true, false)) {
                String fixture = (gemini ? GEMINI : RESPONSES).replace("\n", "");
                var keyHeader = gemini ? "x-goog-api-key" : "Authorization";
                try (var endpoint = FakeOpenAiEndpoint.start((body, exchange) -> {
                    if (!exchange.getRequestHeaders().containsKey(keyHeader)) {
                        FakeOpenAiEndpoint.json(exchange, 401, "{}");
                        return;
                    }
                    boolean wireStream = gemini ? "alt=sse".equals(exchange.getRequestURI().getQuery()) : body.get("stream").getAsBoolean();
                    if (wireStream) {
                        var event = gemini ? fixture : "{\"type\":\"response.completed\",\"response\":" + fixture + "}";
                        FakeOpenAiEndpoint.sse(exchange, "data: " + event);
                    } else FakeOpenAiEndpoint.json(exchange, 200, fixture);
                }); var driver = BlackBoxDriver.start(new BlackBoxConfig(root, endpoint.baseUrl())
                        .wireCompat(new LlmWireCompat(true, LlmWireCompat.MaxTokensField.MAX_TOKENS, style)))) {
                    String owner = "module.blackbox";
                    var tools = List.of(LLMToolSpecPayload.noArguments("lookup", ""));
                    var id = driver.session(owner, new LLMSessionPayload(LLMSessionPayload.Action.CREATE, null, "sys", tools)).sessionId();
                    var input = new MessageItemPayload("user", "ask", "", List.of(), "", null,
                            List.of(new LLMContentPart(LLMContentPart.Kind.IMAGE, "", "image/png", "AQ==", "", "")));
                    var first = driver.prompt(new LLMPromptRequestPayload("one", List.of(input), List.of(), "required",
                            streaming, true, 64, null, null, id, null));
                    assertTrue(first.result().isCompleted(), first.result()::errorMessage);
                    assertEquals("hint", first.result().thinkingContent());
                    assertEquals(9, first.result().usage().promptTokens());
                    assertEquals(1, first.result().toolCalls().size());
                    assertNotNull(first.result().assistantMessage().continuation());
                    var usage = driver.primitive(LLMPrimitiveQueryPayload.usage("usage")).usage();
                    assertEquals(4, usage.cacheHitInputTokens());
                    driver.session(owner, new LLMSessionPayload(LLMSessionPayload.Action.CLOSE, id, null));
                    driver.session(owner, new LLMSessionPayload(LLMSessionPayload.Action.RESUME, id, null));
                    String call = first.result().toolCalls().getFirst().id();
                    var second = driver.prompt(new LLMPromptRequestPayload("two", List.of(MessageItemPayload.toolResult(call, "42")),
                            List.of(), null, !streaming, false, 64, null, null, id,
                            new LLMResponseFormat("answer", "{\"type\":\"object\"}", true)));
                    assertTrue(second.result().isCompleted(), second.result()::errorMessage);
                    assertEquals("", second.result().thinkingContent());
                    assertEquals(2, endpoint.requests().size());
                    JsonObject sent = endpoint.requests().getLast();
                    if (gemini) {
                        var turns = sent.getAsJsonArray("contents");
                        assertEquals("AQ==", turns.get(0).getAsJsonObject().getAsJsonArray("parts")
                                .get(1).getAsJsonObject().getAsJsonObject("inlineData").get("data").getAsString());
                        var replay = turns.get(1).getAsJsonObject().getAsJsonArray("parts");
                        assertEquals("hint", replay.get(0).getAsJsonObject().get("text").getAsString());
                        assertTrue(replay.get(0).getAsJsonObject().get("thought").getAsBoolean());
                        assertEquals("signed-text", replay.get(0).getAsJsonObject().get("thoughtSignature").getAsString());
                        assertEquals("opaque", replay.get(1).getAsJsonObject().get("thoughtSignature").getAsString());
                        var functionResponse = turns.get(2).getAsJsonObject().getAsJsonArray("parts")
                                .get(0).getAsJsonObject().getAsJsonObject("functionResponse");
                        assertEquals("lookup", functionResponse.get("name").getAsString());
                        assertFalse(replay.get(1).getAsJsonObject().getAsJsonObject("functionCall").has("id"));
                        assertFalse(functionResponse.has("id"));
                        assertTrue(sent.getAsJsonObject("generationConfig").has("responseJsonSchema"));
                    } else {
                        var items = sent.getAsJsonArray("input");
                        assertEquals("opaque", items.get(2).getAsJsonObject().get("encrypted_content").getAsString());
                        assertEquals("c1", items.get(4).getAsJsonObject().get("call_id").getAsString());
                        assertTrue(sent.getAsJsonObject("text").getAsJsonObject("format").has("schema"));
                    }
                }
            }
        }
    }
}
