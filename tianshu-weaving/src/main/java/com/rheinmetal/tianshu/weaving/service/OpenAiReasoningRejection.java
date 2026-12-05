package com.rheinmetal.tianshu.weaving.service;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Recognizes parameter validation errors only for controls actually emitted on this request. */
final class OpenAiReasoningRejection {
    private static final Set<String> INVALID_CODES = Set.of("unsupported_value", "invalid_value",
            "unsupported_parameter", "unknown_parameter", "invalid_enum_value", "invalid_parameter_value");
    private static final Pattern VALIDATION = Pattern.compile(
            "unsupported|not supported|does not support|invalid (?:value|parameter)|must be one of|unknown parameter|only supports");
    private static final Pattern NAMED_REJECTION = Pattern.compile(
            "(?:unsupported (?:parameter|value)|invalid (?:parameter|value)|unknown parameter|does not support)"
                    + "(?: for)?[ :'/\"`]*(reasoning_effort|thinking(?:\\.type)?)\\b"
                    + "|\\b(reasoning_effort|thinking(?:\\.type)?)['\"` :]*(?:is |are )?"
                    + "(?:unsupported|not supported|invalid|must be one of|only supports)");

    private OpenAiReasoningRejection() {
    }

    static boolean matches(String body, JsonObject sent) {
        String response = body.strip();
        if (!response.startsWith("{")) {
            return namesRejectedField(response.toLowerCase(Locale.ROOT), sent);
        }
        JsonElement error;
        try {
            error = JsonParser.parseString(response);
        } catch (JsonParseException malformed) {
            return false;
        }
        if (!error.isJsonObject()) {
            return false;
        }
        JsonObject object = error.getAsJsonObject();
        if (object.has("error")) {
            error = object.get("error");
            if (!error.isJsonObject()) {
                return error.isJsonPrimitive() && namesRejectedField(text(error), sent);
            }
            object = error.getAsJsonObject();
        }
        if (object.has("details") && object.get("details").isJsonArray()) {
            for (var detail : object.getAsJsonArray("details")) {
                if (!detail.isJsonObject()) continue;
                var fields = detail.getAsJsonObject().get("fieldViolations");
                if (fields == null || !fields.isJsonArray()) continue;
                for (var field : fields.getAsJsonArray()) {
                    if (field.isJsonObject() && sentField(text(field.getAsJsonObject().get("field")), sent)) return true;
                }
            }
        }
        String param = text(object.get("param"));
        String message = text(object.get("message"));
        if (!param.isEmpty()) {
            return sentField(param, sent) && (INVALID_CODES.contains(text(object.get("code")))
                    || VALIDATION.matcher(message).find());
        }
        return namesRejectedField(message, sent);
    }

    private static boolean namesRejectedField(String message, JsonObject sent) {
        var match = NAMED_REJECTION.matcher(message);
        return match.find() && sentField(match.group(1) == null ? match.group(2) : match.group(1), sent);
    }

    private static boolean sentField(String field, JsonObject sent) {
        String key = field.replace("_", "").toLowerCase(Locale.ROOT);
        return switch (key) {
            case "thinking.type", "thinking" -> sent.has("thinking");
            case "reasoningeffort" -> sent.has("reasoning_effort");
            case "reasoning.effort" -> sent.has("reasoning.effort");
            case "generationconfig.thinkingconfig.thinkinglevel" -> sent.has("thinkingLevel");
            case "generationconfig.thinkingconfig.thinkingbudget" -> sent.has("thinkingBudget");
            default -> false;
        };
    }

    private static String text(JsonElement element) {
        return element != null && element.isJsonPrimitive()
                ? element.getAsString().trim().toLowerCase(Locale.ROOT) : "";
    }
}
