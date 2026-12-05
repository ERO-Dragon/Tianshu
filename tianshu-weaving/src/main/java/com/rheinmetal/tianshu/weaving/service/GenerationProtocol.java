package com.rheinmetal.tianshu.weaving.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.TypeAdapter;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.google.gson.JsonParseException;
import com.rheinmetal.tianshu.weaving.contract.LLMToolSpecPayload;
import com.rheinmetal.tianshu.foundry.llm.LlmTokenUsage;
import com.rheinmetal.tianshu.weaving.contract.LLMContinuation;
import com.rheinmetal.tianshu.weaving.contract.LLMToolCallPayload;
import com.rheinmetal.tianshu.weaving.settings.LlmReasoningProfile;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Request and reply mappings for protocols with native conversation items. */
interface GenerationProtocol {
    String endpoint(String base, String model, boolean stream);
    JsonObject request(String model, LlmPrompt prompt, LlmReasoningProfile profile, boolean stream);
    void decode(JsonObject frame, boolean streaming, Reply reply);

    default Reply newReply(String origin, boolean capture, Consumer<String> text, Consumer<String> thinking) {
        return new Reply(origin, capture, text, thinking);
    }

    default void doneMarker(Reply reply) {}

    default boolean terminalEvent(Reply reply) { return false; }

    static JsonObject object(String key, String value) {
        var obj = new JsonObject();
        obj.addProperty(key, value);
        return obj;
    }

    TypeAdapter<JsonElement> JSON_ELEMENT = new Gson().getAdapter(JsonElement.class);

    static JsonObject requestObject(String raw, String errorCode) {
        if (raw != null) {
            try (var reader = new JsonReader(new StringReader(raw))) {
                if (reader.peek() != JsonToken.BEGIN_OBJECT) throw new LlmRequestRejectedException(errorCode);
                var element = JSON_ELEMENT.read(reader);
                if (reader.peek() == JsonToken.END_DOCUMENT) return element.getAsJsonObject();
            } catch (IOException | JsonParseException ignored) {
                // Parser diagnostics can include pieces of the caller's payload.
            }
        }
        throw new LlmRequestRejectedException(errorCode);
    }

    /** Provider details pass through the transport's credential scrubbing and size bounds. */
    default JsonObject failure(JsonObject frame) {
        var error = frame.get("error");
        if (error == null || error.isJsonNull()) return null;
        var detail = new JsonObject();
        detail.add("error", error);
        if (frame.has("code")) detail.add("code", frame.get("code"));
        return detail;
    }

    static JsonArray singleItemArray(JsonObject item) {
        var array = new JsonArray();
        array.add(item);
        return array;
    }

    static String string(JsonObject object, String key) {
        var value = object.get(key);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : "";
    }

    static JsonArray items(JsonObject object, String key) {
        return object.has(key) ? object.getAsJsonArray(key) : new JsonArray();
    }

    static JsonObject function(LLMToolSpecPayload spec) {
        var function = object("name", spec.name());
        function.addProperty("description", spec.description());
        function.add("parameters", ChatCompletionsGeneration.parametersOf(spec.parametersJson()));
        return function;
    }

    static String effort(LlmPrompt prompt, LlmReasoningProfile profile) {
        if (!profile.hasControl()) return "";
        var level = profile.levelName(prompt.reasoningTier() == null ? profile.defaultTier() : prompt.reasoningTier());
        return level == null ? "none" : level;
    }

    class Reply {
        private final String origin;
        private final boolean capture;
        private final Consumer<String> onText;
        private final Consumer<String> onThinking;
        final StringBuilder text = new StringBuilder();
        final StringBuilder thinking = new StringBuilder();
        final List<LLMToolCallPayload> calls = new ArrayList<>();
        final List<String> reasoning = new ArrayList<>();
        final List<LLMContinuation.SignedPart> signed = new ArrayList<>();
        Integer input;
        int output;
        int hit = -1;
        int miss = -1;
        boolean finished;
        boolean truncated;

        Reply(String origin, boolean capture, Consumer<String> onText, Consumer<String> onThinking) {
            this.origin = origin;
            this.capture = capture;
            this.onText = onText;
            this.onThinking = onThinking;
        }

        void append(String value, boolean thought) {
            if (value.isEmpty() || (thought && !capture)) return;
            (thought ? thinking : text).append(value);
            var observer = thought ? onThinking : onText;
            if (observer != null) observer.accept(value);
        }

        void completeText(String finalValue, boolean thought) {
            if (thought && !capture) return;
            String prefix = (thought ? thinking : text).toString();
            if (!finalValue.startsWith(prefix)) throw new IllegalStateException("REMOTE_LLM_INCONSISTENT_RESPONSE");
            append(finalValue.substring(prefix.length()), thought);
        }

        LlmInferenceResult finish() {
            if (!finished) throw new IllegalStateException("REMOTE_LLM_INCOMPLETE_RESPONSE");
            if (signed.stream().noneMatch(part -> !part.signature().isEmpty())) signed.clear();
            if (calls.stream().anyMatch(c -> c.id().isBlank() || c.name().isBlank())) {
                throw new IllegalStateException("REMOTE_LLM_INVALID_TOOL_CALL");
            }
            var continuation = reasoning.isEmpty() && signed.isEmpty() ? null : new LLMContinuation(origin, reasoning, signed);
            return new LlmInferenceResult(text.toString(), new LlmTokenUsage(input == null ? 0 : input, output),
                    thinking.toString(), calls, truncated, input != null, continuation);
        }
    }
}
