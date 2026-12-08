package com.rheinmetal.tianshu.weaving.service;

import com.rheinmetal.tianshu.weaving.settings.LlmWireCompat.ApiStyle;
import com.google.gson.*;
import com.rheinmetal.tianshu.weaving.contract.LLMContinuation;
import com.rheinmetal.tianshu.weaving.contract.LLMToolCallPayload;
import com.rheinmetal.tianshu.weaving.settings.LlmReasoningProfile;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import static com.rheinmetal.tianshu.weaving.service.GenerationProtocol.*;

final class GeminiGeneration implements GenerationProtocol {
    private static final String LOCAL_ID = "weaving-gemini-";

    public String endpoint(String base, String model, boolean stream) {
        String id = model.startsWith("models/") ? model.substring(7) : model;
        if (!id.matches("[a-zA-Z0-9._-]+")) throw new LlmRequestRejectedException("LLM_INVALID_MODEL_ID");
        return base + "/models/" + id + (stream ? ":streamGenerateContent?alt=sse" : ":generateContent");
    }

    public JsonObject request(String model, LlmPrompt prompt, LlmReasoningProfile profile, boolean stream) {
        var root = new JsonObject();
        var contents = new JsonArray();
        var system = new JsonArray();
        var previousCalls = new HashMap<String, LLMToolCallPayload>();
        for (var message : prompt.messages()) {
            if (message.role().equals("system")) {
                system.add(object("text", message.content()));
                continue;
            }
            boolean assistant = message.role().equals("assistant");
            var parts = new JsonArray();
            if (message.role().equals("tool")) {
                var call = previousCalls.get(message.toolCallId());
                if (call == null) throw new LlmRequestRejectedException("LLM_UNKNOWN_TOOL_CALL");
                parts.add(functionResponse(call, message.content()));
            } else {
                var calls = new HashMap<String, LLMToolCallPayload>();
                for (var call : message.toolCalls()) {
                    calls.put(call.id(), call);
                    previousCalls.put(call.id(), call);
                }
                if (message.continuation() != null && !message.continuation().signatures().isEmpty()) {
                    for (var saved : message.continuation().signatures()) parts.add(replay(saved, calls));
                    if (!calls.isEmpty()) throw new LlmRequestRejectedException("LLM_INVALID_CONTINUATION");
                } else {
                    if (!message.content().isEmpty() || (calls.isEmpty() && message.parts().isEmpty())) parts.add(object("text", message.content()));
                    for (var part : message.parts()) parts.add(GenerationContent.gemini(part));
                    for (var call : message.toolCalls()) parts.add(functionCall(call));
                }
            }
            var role = assistant ? "model" : "user";
            JsonObject last = contents.isEmpty() ? null : contents.get(contents.size()-1).getAsJsonObject();
            if (last != null && role.equals(string(last, "role"))) {
                last.getAsJsonArray("parts").addAll(parts);
            } else {
                var turn = object("role", role);
                turn.add("parts", parts);
                contents.add(turn);
            }
        }
        root.add("contents", contents);
        if (!system.isEmpty()) {
            var instruction = new JsonObject();
            instruction.add("parts", system);
            root.add("systemInstruction", instruction);
        }
        var config = new JsonObject();
        if (prompt.maxTokens() > 0) config.addProperty("maxOutputTokens", prompt.maxTokens());
        if (prompt.sampling().temperature() != null) config.addProperty("temperature", prompt.sampling().temperature());
        if (prompt.sampling().topP() != null) config.addProperty("topP", prompt.sampling().topP());
        if (prompt.sampling().presencePenalty() != null) config.addProperty("presencePenalty", prompt.sampling().presencePenalty());
        if (prompt.sampling().frequencyPenalty() != null) config.addProperty("frequencyPenalty", prompt.sampling().frequencyPenalty());
        var thinking = new JsonObject();
        if (prompt.captureThinkingContent()) thinking.addProperty("includeThoughts", true);
        var effort = effort(prompt, profile);
        if ("none".equals(effort)) thinking.addProperty("thinkingBudget", 0);
        else if (!effort.isEmpty()) thinking.addProperty("thinkingLevel", effort.toUpperCase(Locale.ROOT));
        if (!thinking.isEmpty()) config.add("thinkingConfig", thinking);
        GenerationContent.format(config, prompt.responseFormat(), ApiStyle.GEMINI);
        if (!config.isEmpty()) root.add("generationConfig", config);
        if (prompt.offersTools()) {
            var functions = new JsonArray();
            for (var spec : prompt.tools()) functions.add(GenerationProtocol.function(spec));
            var declarations = new JsonObject();
            declarations.add("functionDeclarations", functions);
            root.add("tools", singleItemArray(declarations));
            if (prompt.toolChoice() != null) {
                String mode = switch (prompt.toolChoice()) {
                    case "required" -> "ANY";
                    case "auto" -> "AUTO";
                    case "none" -> "NONE";
                    default -> throw new LlmRequestRejectedException("LLM_INVALID_TOOL_CHOICE");
                };
                var tools = new JsonObject();
                tools.add("functionCallingConfig", object("mode", mode));
                root.add("toolConfig", tools);
            }
        }
        return root;
    }

    private static JsonObject functionReference(LLMToolCallPayload call) {
        var function = object("name", call.name());
        if (!call.id().startsWith(LOCAL_ID)) function.addProperty("id", call.id());
        return function;
    }

    private static JsonObject functionResponse(LLMToolCallPayload call, String output) {
        var function = functionReference(call);
        function.add("response", object("output", output));
        var part = new JsonObject();
        part.add("functionResponse", function);
        return part;
    }

    private static JsonObject functionCall(LLMToolCallPayload call) {
        var function = functionReference(call);
        function.add("args", requestObject(call.argumentsJson(), "LLM_INVALID_TOOL_ARGUMENTS"));
        var part = new JsonObject();
        part.add("functionCall", function);
        return part;
    }

    private static JsonObject replay(LLMContinuation.SignedPart saved, Map<String, LLMToolCallPayload> calls) {
        JsonObject part;
        if (saved.toolCallId().isEmpty()) {
            part = object("text", saved.text());
        } else {
            var call = calls.remove(saved.toolCallId());
            if (call == null) throw new LlmRequestRejectedException("LLM_INVALID_CONTINUATION");
            part = functionCall(call);
        }
        if (saved.thought()) part.addProperty("thought", true);
        if (!saved.signature().isEmpty()) part.addProperty("thoughtSignature", saved.signature());
        return part;
    }

    @Override
    public JsonObject failure(JsonObject frame) {
        var error = GenerationProtocol.super.failure(frame);
        if (error != null) return error;
        var feedback = frame.getAsJsonObject("promptFeedback");
        if (feedback != null && !string(feedback, "blockReason").isEmpty()) {
            return rejection(feedback, "blockReason", "blockReasonMessage");
        }
        var candidates = items(frame, "candidates");
        if (!candidates.isEmpty()) {
            var candidate = candidates.get(0).getAsJsonObject();
            String reason = string(candidate, "finishReason");
            if (!reason.isEmpty() && !reason.equals("STOP") && !reason.equals("MAX_TOKENS")) {
                return rejection(candidate, "finishReason", "finishMessage");
            }
        }
        return null;
    }

    private static JsonObject rejection(JsonObject source, String codeKey, String messageKey) {
        var detail = object("code", string(source, codeKey));
        detail.addProperty("message", string(source, messageKey));
        return detail;
    }

    public void decode(JsonObject frame, boolean streaming, Reply reply) {
        var candidates = items(frame, "candidates");
        if (!candidates.isEmpty()) {
            var candidate = candidates.get(0).getAsJsonObject();
            var content = candidate.getAsJsonObject("content");
            if (content != null) for (var element : items(content, "parts")) {
                var part = element.getAsJsonObject();
                boolean thought = part.has("thought") && part.get("thought").getAsBoolean();
                String text = string(part, "text");
                reply.append(text, thought);
                String callId = "";
                if (part.has("functionCall")) {
                    var function = part.getAsJsonObject("functionCall");
                    callId = string(function, "id");
                    if (callId.isEmpty()) callId = LOCAL_ID + UUID.randomUUID();
                    var args = function.getAsJsonObject("args");
                    reply.calls.add(new LLMToolCallPayload(callId, string(function, "name"), args == null ? "{}" : args.toString()));
                }
                String signature = string(part, "thoughtSignature");
                if (!thought || !signature.isEmpty()) {
                    reply.signed.add(new LLMContinuation.SignedPart(callId, text, thought, signature));
                }
            }
            String reason = string(candidate, "finishReason");
            if (!reason.isEmpty()) {
                reply.finished = true;
                reply.truncated = reason.equals("MAX_TOKENS");
            }
        }
        var usage = frame.getAsJsonObject("usageMetadata");
        if (usage != null) {
            if (usage.has("promptTokenCount")) reply.input = usage.get("promptTokenCount").getAsInt();
            if (usage.has("totalTokenCount") && reply.input != null) reply.output = Math.max(0, usage.get("totalTokenCount").getAsInt() - reply.input);
            else if (usage.has("candidatesTokenCount")) reply.output = usage.get("candidatesTokenCount").getAsInt()
                    + (usage.has("thoughtsTokenCount") ? usage.get("thoughtsTokenCount").getAsInt() : 0);
            if (usage.has("cachedContentTokenCount")) reply.hit = usage.get("cachedContentTokenCount").getAsInt();
        }
    }
}
