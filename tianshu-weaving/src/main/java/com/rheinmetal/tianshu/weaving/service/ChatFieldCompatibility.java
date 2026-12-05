package com.rheinmetal.tianshu.weaving.service;

import com.google.gson.JsonObject;
import java.util.Set;

/** Learns explicitly rejected transport fields for one configured endpoint/model instance. */
final class ChatFieldCompatibility {
    private static final Set<String> UNSUPPORTED = Set.of("unknown_parameter", "unsupported_parameter",
            "unrecognized_request_argument");
    private volatile boolean omitStreamOptions;
    private volatile String tokenLimitField;

    void apply(JsonObject request) {
        if (omitStreamOptions) request.remove("stream_options");
        String preferred = tokenLimitField;
        if (preferred != null) moveLimit(request, preferred);
    }

    boolean adapt(int status, String errorBody, JsonObject request, Set<String> attempted) {
        if (status != 400 && status != 422) return false;
        var envelope = OpenAiChatStreamParser.parseObject(errorBody);
        if (envelope == null || !envelope.has("error") || !envelope.get("error").isJsonObject()) return false;
        var error = envelope.getAsJsonObject("error");
        if (!UNSUPPORTED.contains(GenerationProtocol.string(error, "code"))) return false;
        String field = GenerationProtocol.string(error, "param");
        if (!request.has(field)) return false;
        if ("stream_options".equals(field) && attempted.add(field)) {
            omitStreamOptions = true;
            request.remove(field);
            return true;
        }
        if (("max_tokens".equals(field) || "max_completion_tokens".equals(field)) && attempted.add("limit")) {
            String next = field.equals("max_tokens") ? "max_completion_tokens" : "max_tokens";
            moveLimit(request, next);
            tokenLimitField = next;
            return true;
        }
        return false;
    }

    private static void moveLimit(JsonObject request, String name) {
        String other = name.equals("max_tokens") ? "max_completion_tokens" : "max_tokens";
        if (request.has(other)) request.add(name, request.remove(other));
    }
}
