package com.rheinmetal.tianshu.weaving.service;

import com.rheinmetal.tianshu.weaving.settings.LlmWireCompat.ApiStyle;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.weaving.contract.LLMToolCallPayload;
import com.rheinmetal.tianshu.weaving.settings.LlmReasoningProfile;
import static com.rheinmetal.tianshu.weaving.service.GenerationProtocol.*;

final class ResponsesGeneration implements GenerationProtocol {
    public String endpoint(String base, String model, boolean stream) {
        return base.endsWith("/responses") ? base : base + "/responses";
    }

    public JsonObject request(String model, LlmPrompt prompt, LlmReasoningProfile profile, boolean stream) {
        var root = object("model", model);
        root.addProperty("stream", stream);
        root.addProperty("store", false);
        var include = new JsonArray();
        include.add("reasoning.encrypted_content");
        root.add("include", include);
        var input = new JsonArray();
        for (var message : prompt.messages()) {
            if ("tool".equals(message.role())) {
                var item = object("type", "function_call_output");
                item.addProperty("call_id", message.toolCallId());
                item.addProperty("output", message.content());
                input.add(item);
                continue;
            }
            if (message.continuation() != null) {
                for (String encoded : message.continuation().reasoningItems()) {
                    var item = requestObject(encoded, "LLM_INVALID_CONTINUATION");
                    if (!"reasoning".equals(string(item, "type"))) throw new LlmRequestRejectedException("LLM_INVALID_CONTINUATION");
                    input.add(item);
                }
            }
            if (!message.content().isEmpty() || message.toolCalls().isEmpty()) {
                var item = object("role", message.role());
                item.add("content", GenerationContent.openAi(message, ApiStyle.RESPONSES));
                input.add(item);
            }
            for (var tool : message.toolCalls()) {
                var item = object("type", "function_call");
                item.addProperty("call_id", tool.id());
                item.addProperty("name", tool.name());
                item.addProperty("arguments", tool.argumentsJson());
                input.add(item);
            }
        }
        root.add("input", input);
        if (prompt.offersTools()) {
            var tools = new JsonArray();
            for (var spec : prompt.tools()) {
                var function = GenerationProtocol.function(spec);
                function.addProperty("type", "function");
                tools.add(function);
            }
            root.add("tools", tools);
            if (prompt.toolChoice() != null) root.addProperty("tool_choice", prompt.toolChoice());
        }
        var reasoning = new JsonObject();
        String effort = effort(prompt, profile);
        if (!effort.isEmpty()) reasoning.addProperty("effort", effort);
        if (prompt.captureThinkingContent()) reasoning.addProperty("summary", "auto");
        if (!reasoning.isEmpty()) root.add("reasoning", reasoning);
        if (prompt.maxTokens() > 0) root.addProperty("max_output_tokens", prompt.maxTokens());
        if (prompt.sampling().temperature() != null) root.addProperty("temperature", prompt.sampling().temperature());
        if (prompt.sampling().topP() != null) root.addProperty("top_p", prompt.sampling().topP());
        GenerationContent.format(root, prompt.responseFormat(), ApiStyle.RESPONSES);
        return root;
    }

    @Override
    public JsonObject failure(JsonObject frame) {
        var error = GenerationProtocol.super.failure(frame);
        if (error != null) return error;
        return switch (string(frame, "type")) {
            case "error" -> frame;
            case "response.failed" -> {
                var response = responseOf(frame);
                var cause = GenerationProtocol.super.failure(response);
                yield cause != null ? cause : object("code", "response.failed");
            }
            default -> null;
        };
    }

    private static JsonObject responseOf(JsonObject frame) {
        var response = frame.get("response");
        if (response == null || !response.isJsonObject()) {
            throw new IllegalStateException("REMOTE_LLM_INVALID_RESPONSE response");
        }
        return response.getAsJsonObject();
    }

    public void decode(JsonObject frame, boolean streaming, Reply reply) {
        if (streaming) {
            switch (string(frame, "type")) {
                case "response.output_text.delta", "response.refusal.delta" -> reply.append(string(frame, "delta"), false);
                case "response.reasoning_summary_text.delta" -> reply.append(string(frame, "delta"), true);
                case "response.completed", "response.incomplete" -> complete(responseOf(frame), reply);
                default -> { }
            }
        } else {
            complete(frame, reply);
        }
    }

    public boolean terminalEvent(Reply reply) { return reply.finished; }

    private static void complete(JsonObject response, Reply reply) {
        var status = string(response, "status");
        if ("incomplete".equals(status)) {
            var detail = response.getAsJsonObject("incomplete_details");
            if (detail == null || !"max_output_tokens".equals(string(detail, "reason"))) {
                throw new IllegalStateException("REMOTE_LLM_INCOMPLETE_RESPONSE");
            }
            reply.truncated = true;
        } else if (!"completed".equals(status)) {
            throw new IllegalStateException("REMOTE_LLM_RESPONSE_FAILED");
        }
        var text = new StringBuilder();
        var thinking = new StringBuilder();
        var output = response.get("output");
        if (output == null || !output.isJsonArray()) throw new IllegalStateException("REMOTE_LLM_INVALID_RESPONSE output");
        for (var element : output.getAsJsonArray()) {
            var item = element.getAsJsonObject();
            switch (string(item, "type")) {
                case "reasoning" -> {
                    for (var part : items(item, "summary")) thinking.append(string(part.getAsJsonObject(), "text"));
                    if (!string(item, "encrypted_content").isEmpty()) {
                        var replay = object("type", "reasoning");
                        replay.addProperty("id", string(item, "id"));
                        replay.addProperty("encrypted_content", string(item, "encrypted_content"));
                        replay.add("summary", new JsonArray());
                        reply.reasoning.add(replay.toString());
                    }
                }
                case "message" -> {
                    for (var part : items(item, "content")) {
                        var content = part.getAsJsonObject();
                        text.append(string(content, "refusal".equals(string(content, "type")) ? "refusal" : "text"));
                    }
                }
                case "function_call" -> reply.calls.add(new LLMToolCallPayload(string(item, "call_id"),
                        string(item, "name"), string(item, "arguments")));
                default -> { }
            }
        }
        reply.completeText(text.toString(), false);
        reply.completeText(thinking.toString(), true);
        if (response.has("usage") && response.get("usage").isJsonObject()) {
            var usage = response.getAsJsonObject("usage");
            if (usage.has("input_tokens")) reply.input = usage.get("input_tokens").getAsInt();
            if (usage.has("output_tokens")) reply.output = usage.get("output_tokens").getAsInt();
            var details = usage.getAsJsonObject("input_tokens_details");
            if (details != null && details.has("cached_tokens")) reply.hit = details.get("cached_tokens").getAsInt();
        }
        reply.finished = true;
    }
}
