package com.rheinmetal.tianshu.weaving.contract;

import com.rheinmetal.tianshu.protocol.ITianshuPayload;
import java.util.List;

public record LLMSessionResultPayload(String sessionId, List<LLMPromptRequestPayload.MessageItemPayload> messages,
                                      String errorCode, ContextUsage contextUsage, List<SessionEntry> sessions) implements ITianshuPayload {
    /** Machine-readable next step for session errors, including errors returned by a prompt request. */
    public enum Recovery { CORRECT_REQUEST, CHECK_SESSION, WAIT_FOR_TURN, RELEASE_CAPACITY, CHECK_STORAGE }

    public static Recovery recoveryFor(String code) {
        if (code == null) {
            return null;
        }
        return switch (code) {
            case "LLM_SESSION_ID_REQUIRED", "LLM_ADVANCED_SESSION_ID", "LLM_SESSION_INPUT_ROLE",
                    "LLM_SESSION_TOOLS_ON_CREATE", "LLM_INVALID_SESSION_REQUEST", "LLM_SESSION_RECORD_TOO_LARGE" -> Recovery.CORRECT_REQUEST;
            case "LLM_SESSION_NOT_FOUND" -> Recovery.CHECK_SESSION;
            case "LLM_SESSION_BUSY" -> Recovery.WAIT_FOR_TURN;
            case "LLM_SESSION_LIMIT" -> Recovery.RELEASE_CAPACITY;
            case "LLM_SESSION_STORAGE_FAILED" -> Recovery.CHECK_STORAGE;
            default -> null;
        };
    }

    public record SessionEntry(String sessionId, String creationDate) implements ITianshuPayload {}

    public LLMSessionResultPayload(String sessionId, List<LLMPromptRequestPayload.MessageItemPayload> messages,
                                   String errorCode, ContextUsage contextUsage) {
        this(sessionId, messages, errorCode, contextUsage, List.of());
    }

    public record ContextUsage(int messageCount, int estimatedPromptTokens, int contextWindowTokens,
                               int promptBudgetTokens, Integer remainingPromptTokens,
                               PromptMeasurement lastRequest) implements ITianshuPayload {}

    /** Input measured by the provider for the last committed request and the configured window at that time. */
    public record PromptMeasurement(int promptTokens, int contextWindowTokens, Double windowPercent) implements ITianshuPayload {
        public PromptMeasurement {
            windowPercent = contextWindowTokens > 0 ? 100.0 * promptTokens / contextWindowTokens : null;
        }

        public PromptMeasurement(int promptTokens, int contextWindowTokens) {
            this(promptTokens, contextWindowTokens, null);
        }
    }

    public LLMSessionResultPayload(String sessionId, List<LLMPromptRequestPayload.MessageItemPayload> messages,
                                   String errorCode) {
        this(sessionId, messages, errorCode, null);
    }

    public LLMSessionResultPayload {
        sessions = sessions == null ? List.of() : List.copyOf(sessions);
        messages = messages == null ? List.of() : List.copyOf(messages);
    }
}
