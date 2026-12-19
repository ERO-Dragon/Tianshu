package com.rheinmetal.tianshu.api.agent;

import com.google.gson.JsonObject;

/** The original tool envelope for a completed agent task. */
public record AgentTaskResult(AgentTask task, JsonObject envelope) {
    public AgentTaskResult {
        envelope = envelope == null ? null : envelope.deepCopy();
    }

    @Override
    public JsonObject envelope() {
        return envelope == null ? null : envelope.deepCopy();
    }
}
