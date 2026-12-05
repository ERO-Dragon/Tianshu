package com.rheinmetal.tianshu.weaving.contract;

import com.rheinmetal.tianshu.protocol.ITianshuPayload;

import java.util.List;

/** Session metadata and tools are declared once on creation. */
public record LLMSessionPayload(Action action, String sessionId, String systemPrompt,
                                List<LLMToolSpecPayload> tools) implements ITianshuPayload {
    public LLMSessionPayload {
        tools = tools == null ? List.of() : List.copyOf(tools);
    }

    public LLMSessionPayload(Action action, String sessionId, String systemPrompt) {
        this(action, sessionId, systemPrompt, List.of());
    }

    public enum Action { CREATE, READ, RESUME, CLOSE, STATUS, LIST, DELETE }
}
