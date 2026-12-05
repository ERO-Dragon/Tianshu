package com.rheinmetal.tianshu.weaving.blackbox;

import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.weaving.contract.*;
import com.rheinmetal.tianshu.weaving.contract.LLMPromptRequestPayload.MessageItemPayload;
import com.rheinmetal.tianshu.weaving.settings.LlmWireCompat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class NativeGenerationBlackBoxTest {
    @TempDir Path root;
    private static final String RESPONSES = """
            {"status":"completed","output":[{"type":"reasoning","id":"rs_1","summary":[{"type":"summary_text","text":"hint"}],
              "encrypted_content":"opaque"},{"type":"function_call","call_id":"c1","name":"lookup","arguments":"{}"}],
              "usage":{"input_tokens":9,"output_tokens":3,"input_tokens_details":{"cached_tokens":4}}}
            """;
    private static final String GEMINI = """
            {"candidates":[{"content":{"role":"model","parts":[{"text":"hint","thought":true},
              {"functionCall":{"name":"lookup","args":{}},"thoughtSignature":"opaque"}]},"finishReason":"STOP"}],
              "usageMetadata":{"promptTokenCount":9,"totalTokenCount":12,"cachedContentTokenCount":4}}
            """;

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
                        assertEquals("opaque", turns.get(1).getAsJsonObject().getAsJsonArray("parts")
                                .get(0).getAsJsonObject().get("thoughtSignature").getAsString());
                        assertEquals("lookup", turns.get(2).getAsJsonObject().getAsJsonArray("parts")
                                .get(0).getAsJsonObject().getAsJsonObject("functionResponse").get("name").getAsString());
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
