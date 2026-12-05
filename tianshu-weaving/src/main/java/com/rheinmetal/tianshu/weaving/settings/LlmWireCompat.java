package com.rheinmetal.tianshu.weaving.settings;

/** Wire protocol, authentication header and optional Chat Completions fields for a model entry. */
public record LlmWireCompat(boolean includeStreamUsage, MaxTokensField maxTokensField, ApiStyle apiStyle, String apiKeyHeader) {

    public enum ApiStyle { CHAT_COMPLETIONS, RESPONSES, GEMINI }

    public LlmWireCompat(boolean includeStreamUsage, MaxTokensField maxTokensField) {
        this(includeStreamUsage, maxTokensField, ApiStyle.CHAT_COMPLETIONS);
    }

    public LlmWireCompat(boolean includeStreamUsage, MaxTokensField maxTokensField, ApiStyle apiStyle) {
        this(includeStreamUsage, maxTokensField, apiStyle, "");
    }

    public void authenticate(java.net.http.HttpRequest.Builder request, String key) {
        if (key == null || key.isEmpty()) return;
        if (!apiKeyHeader.isEmpty()) request.header(apiKeyHeader, key);
        else if (apiStyle == ApiStyle.GEMINI) request.header("x-goog-api-key", key);
        else request.header("Authorization", "Bearer " + key);
    }

    /** Which request field carries the completion limit. */
    public enum MaxTokensField {
        /** The long-standing field; accepted by most OpenAI-compatible gateways, including DeepSeek. */
        MAX_TOKENS("max_tokens"),
        /** What newer OpenAI models document; older relays reject it as unknown. */
        MAX_COMPLETION_TOKENS("max_completion_tokens");

        private final String wireName;

        MaxTokensField(String wireName) {
            this.wireName = wireName;
        }

        /** The JSON field name sent to the endpoint. */
        public String wireName() {
            return wireName;
        }
    }

    /** What this build sent before the switch existed: strict OpenAI shape on the established fields. */
    public static final LlmWireCompat DEFAULT = new LlmWireCompat(true, MaxTokensField.MAX_TOKENS);

    public LlmWireCompat {
        apiKeyHeader = apiKeyHeader == null ? "" : apiKeyHeader.trim();
        if (!apiKeyHeader.isEmpty() && !apiKeyHeader.matches("[A-Za-z][A-Za-z0-9_-]*")) {
            throw new IllegalArgumentException("LLM_INVALID_AUTH_HEADER");
        }
        apiStyle = apiStyle == null ? ApiStyle.CHAT_COMPLETIONS : apiStyle;
        maxTokensField = maxTokensField == null ? MaxTokensField.MAX_TOKENS : maxTokensField;
    }

    // --- persistence ------------------------------------------------------------------------------
    /* Stored as includeUsage;maxTokensField[;apiStyle[;apiKeyHeader]]. */

    private static final char FIELD = ';';


    public String encode() {
        String fields = (includeStreamUsage ? '1' : '0') + String.valueOf(FIELD) + maxTokensField.name();
        if (!apiKeyHeader.isEmpty()) return fields + FIELD + apiStyle.name() + FIELD + apiKeyHeader;
        return apiStyle == ApiStyle.CHAT_COMPLETIONS ? fields : fields + FIELD + apiStyle.name();
    }

    /** @return the decoded value, or {@code null} when the text is not one this build understands */
    public static LlmWireCompat decode(String encoded) {
        if (encoded == null || encoded.isBlank()) {
            return null;
        }
        String[] fields = encoded.split(String.valueOf(FIELD), -1);
        if (fields.length < 2 || fields.length > 4) {
            return null;
        }
        MaxTokensField field = parseField(fields[1]);
        if (field == null) {
            return null;
        }
        String includeUsage = fields[0].trim();
        if (!"0".equals(includeUsage) && !"1".equals(includeUsage)) {
            return null;
        }
        try {
            ApiStyle style = fields.length >= 3 ? ApiStyle.valueOf(fields[2]) : ApiStyle.CHAT_COMPLETIONS;
            return new LlmWireCompat("1".equals(includeUsage), field, style, fields.length == 4 ? fields[3] : "");
        } catch (IllegalArgumentException unknownStyle) {
            return null;
        }
    }

    private static MaxTokensField parseField(String raw) {
        String normalized = raw == null ? "" : raw.trim();
        for (MaxTokensField candidate : MaxTokensField.values()) {
            if (candidate.name().equals(normalized)) {
                return candidate;
            }
        }
        return null;
    }
}