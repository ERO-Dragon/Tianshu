package com.rheinmetal.tianshu.weaving.service;

import com.google.gson.*;
import com.rheinmetal.tianshu.weaving.contract.*;
import com.rheinmetal.tianshu.weaving.settings.*;
import com.rheinmetal.tianshu.weaving.settings.LlmWireCompat.ApiStyle;
import java.util.*;
import java.util.function.Consumer;

final class ChatCompletionsGeneration implements GenerationProtocol {
    private final LlmWireCompat wireCompat;
    private final boolean thinkingHistory;

    ChatCompletionsGeneration(LlmWireCompat wireCompat, boolean thinkingHistory) {
        this.wireCompat = wireCompat;
        this.thinkingHistory = thinkingHistory;
    }

    public String endpoint(String base, String model, boolean stream) {
        return base.endsWith("/chat/completions") ? base : base + "/chat/completions";
    }

    private static final class ChatReply extends Reply {
        final Map<Integer, ToolCallAccumulator> fragments = new TreeMap<>();

        ChatReply(String origin, boolean capture, Consumer<String> text, Consumer<String> thinking) {
            super(origin, capture, text, thinking);
        }

        @Override
        LlmInferenceResult finish() {
            for (var fragment : fragments.values()) calls.add(fragment.toPayload());
            return super.finish();
        }
    }

    public Reply newReply(String origin, boolean capture, Consumer<String> text, Consumer<String> thinking) {
        return new ChatReply(origin, capture, text, thinking);
    }

    public void doneMarker(Reply reply) {
        reply.finished = true;
    }

    public void decode(JsonObject frame, boolean streaming, Reply reply) {
        var event = streaming ? OpenAiChatStreamParser.decode(frame, "delta") : OpenAiChatStreamParser.complete(frame);
        reply.append(event.thinking(), true);
        reply.append(event.text(), false);
        var chat = (ChatReply) reply;
        for (var fragment : event.toolCalls()) {
            chat.fragments.computeIfAbsent(fragment.index(), ignored -> new ToolCallAccumulator()).append(fragment);
        }
        if (event.promptTokens() != null) reply.input = event.promptTokens();
        if (event.completionTokens() != null) reply.output = event.completionTokens();
        if (event.cacheHitTokens() != null) reply.hit = event.cacheHitTokens();
        if (event.cacheMissTokens() != null) reply.miss = event.cacheMissTokens();
        if ("content_filter".equals(event.finishReason())) throw new IllegalStateException("REMOTE_LLM_CONTENT_FILTERED");
        if (!event.finishReason().isEmpty() || !streaming) reply.finished = true;
        if ("length".equals(event.finishReason())) reply.truncated = true;
    }

    /** One tool call being assembled across stream fragments. */
    private static final class ToolCallAccumulator {
        private String id = "";
        private String name = "";
        private final StringBuilder arguments = new StringBuilder();

        private void append(OpenAiChatStreamParser.ToolCallDelta fragment) {
            if (id.isEmpty() && !fragment.id().isEmpty()) {
                id = fragment.id();
            }
            if (name.isEmpty() && !fragment.name().isEmpty()) {
                name = fragment.name();
            }
            arguments.append(fragment.argumentsFragment());
        }

        private LLMToolCallPayload toPayload() {
            return new LLMToolCallPayload(id, name, arguments.toString());
        }
    }

    // --- request construction --------------------------------------------------------------------

    /**
     * OpenAI-compatible chat-completions body: the four sampling fields, the reasoning field this
     * provider understands, and the caller's tool catalogue when it offered one.
     *
     * <p>The two optional streaming fields follow {@link LlmWireCompat}: a gateway that predates
     * {@code stream_options} or rejects {@code max_tokens} says so on its own entry, instead of the
     * request always assuming OpenAI's current shape.</p>
     *
     * <p>Tools are only sent when the caller offered them, so a deployment that never uses tools sends
     * exactly the body it always did — and a relay that rejects the field cannot break plain chat.</p>
     */
    public JsonObject request(String model, LlmPrompt prompt, LlmReasoningProfile reasoningProfile, boolean streaming) {
        var effective = wireCompat;
        JsonObject root = new JsonObject();
        root.addProperty("model", model);
        root.add("messages", messageArray(prompt.messages(), thinkingHistory, prompt.offersTools()));
        root.addProperty("stream", streaming);
        if (streaming && effective.includeStreamUsage()) {
            JsonObject streamOptions = new JsonObject();
            streamOptions.addProperty("include_usage", true);
            root.add("stream_options", streamOptions);
        }
        applySampling(root, prompt.sampling());
        applyReasoning(root, reasoningProfile, prompt.reasoningTier());
        if (prompt.maxTokens() > 0) {
            root.addProperty(effective.maxTokensField().wireName(), prompt.maxTokens());
        }
        if (prompt.offersTools()) {
            root.add("tools", toolArray(prompt.tools()));
            if (prompt.toolChoice() != null) {
                root.addProperty("tool_choice", prompt.toolChoice());
            }
        }
        GenerationContent.format(root, prompt.responseFormat(), ApiStyle.CHAT_COMPLETIONS);
        return root;
    }

    static boolean includesThinking(LlmChatMessage message, boolean thinkingHistory, boolean offersTools) {
        return thinkingHistory && (offersTools || !message.toolCalls().isEmpty()) && !message.thinkingContent().isEmpty();
    }

    private static JsonArray messageArray(List<LlmChatMessage> messages, boolean thinkingHistory, boolean offersTools) {
        JsonArray array = new JsonArray();
        if (messages == null) {
            return array;
        }
        for (LlmChatMessage message : messages) {
            if (message == null) {
                continue;
            }
            String role = normalizeRole(message.role());
            JsonObject item = new JsonObject();
            item.addProperty("role", role);
            item.add("content", GenerationContent.openAi(message, ApiStyle.CHAT_COMPLETIONS));
            if (includesThinking(message, thinkingHistory, offersTools)) {
                item.addProperty("reasoning_content", message.thinkingContent());
            }
            // A tool result must name the call it answers, and an assistant turn that asked for calls
            // must replay them; the provider rejects a conversation where either is missing.
            if ("tool".equals(role) && !message.toolCallId().isEmpty()) {
                item.addProperty("tool_call_id", message.toolCallId());
            }
            if (!message.toolCalls().isEmpty()) {
                item.add("tool_calls", toolCallArray(message.toolCalls()));
            }
            array.add(item);
        }
        return array;
    }

    /** The declared catalogue, in OpenAI's function shape. */
    static JsonArray toolArray(List<LLMToolSpecPayload> tools) {
        JsonArray array = new JsonArray();
        for (LLMToolSpecPayload tool : tools) {
            if (tool == null || tool.name().isEmpty()) {
                continue;
            }
            JsonObject function = new JsonObject();
            function.addProperty("name", tool.name());
            if (!tool.description().isEmpty()) {
                function.addProperty("description", tool.description());
            }
            function.add("parameters", parametersOf(tool.parametersJson()));
            JsonObject entry = new JsonObject();
            entry.addProperty("type", "function");
            entry.add("function", function);
            array.add(entry);
        }
        return array;
    }

    /**
     * The arguments schema as an object, or the no-argument schema when the caller's text is not one.
     *
     * <p>A schema that is not a JSON object cannot be sent, and failing the whole request over the
     * shape of one tool would take down a turn the model could otherwise answer; the tool simply
     * becomes argument-less. The caller sees that in the request it built, not in a silent failure.</p>
     */
    static JsonElement parametersOf(String parametersJson) {
        try {
            JsonElement parsed = JsonParser.parseString(parametersJson);
            if (parsed != null && parsed.isJsonObject()) {
                return parsed;
            }
        } catch (RuntimeException malformed) {
            // Falls through to the no-argument schema below.
        }
        return JsonParser.parseString(LLMToolSpecPayload.NO_ARGUMENTS_SCHEMA);
    }

    static JsonArray toolCallArray(List<LLMToolCallPayload> calls) {
        JsonArray array = new JsonArray();
        for (LLMToolCallPayload call : calls) {
            if (call == null) {
                continue;
            }
            JsonObject function = new JsonObject();
            function.addProperty("name", call.name());
            function.addProperty("arguments", call.argumentsJson());
            JsonObject entry = new JsonObject();
            if (!call.id().isEmpty()) {
                entry.addProperty("id", call.id());
            }
            entry.addProperty("type", "function");
            entry.add("function", function);
            array.add(entry);
        }
        return array;
    }

    private static String normalizeRole(String role) {
        if (role == null || role.isBlank()) {
            return "user";
        }
        String normalized = role.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "system", "assistant", "user", "tool" -> normalized;
            default -> "user";
        };
    }

    private static void applySampling(JsonObject root, LLMPromptRequestPayload.SamplingPayload sampling) {
        if (sampling == null) {
            return;
        }
        addClamped(root, "temperature", sampling.temperature(), 0.0F, 2.0F);
        addClamped(root, "top_p", sampling.topP(), 0.0F, 1.0F);
        addClamped(root, "frequency_penalty", sampling.frequencyPenalty(), -2.0F, 2.0F);
        addClamped(root, "presence_penalty", sampling.presencePenalty(), -2.0F, 2.0F);
    }

    /**
     * Encodes the selected tier with the profile's wire shape. {@code tier 0} is the non-thinking
     * slot when the profile has one; every other tier sends the provider's own level name. A missing
     * tier uses the model's default tier, so "no override" still means the documented default
     * (usually low) rather than whatever the endpoint does by itself. A profile without a ladder
     * sends nothing.
     */
    static void applyReasoning(JsonObject root, LlmReasoningProfile profile, Integer tier) {
        if (profile == null || !profile.hasControl()) {
            return;
        }
        String name = profile.levelName(tier == null ? profile.defaultTier() : tier);
        switch (profile.wire()) {
            case DEEPSEEK_THINKING -> {
                JsonObject thinking = new JsonObject();
                thinking.addProperty("type", name == null ? "disabled" : "enabled");
                root.add("thinking", thinking);
                if (name != null) {
                    root.addProperty("reasoning_effort", name);
                }
            }
            case OPENAI_EFFORT -> root.addProperty("reasoning_effort",
                    name == null ? LlmReasoningProfile.OPENAI_NO_EFFORT : name);
            default -> {
                // NONE: no reasoning field exists.
            }
        }
    }

    private static void addClamped(JsonObject root, String field, Float value, float min, float max) {
        if (value == null || value.isNaN() || value.isInfinite()) {
            return;
        }
        root.addProperty(field, Math.max(min, Math.min(max, value)));
    }

}
