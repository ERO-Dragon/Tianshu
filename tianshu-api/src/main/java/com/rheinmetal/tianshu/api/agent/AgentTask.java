package com.rheinmetal.tianshu.api.agent;

import com.rheinmetal.tianshu.api.tool.StopRequestStatus;
import com.rheinmetal.tianshu.api.tool.ToolId;

/** A bounded snapshot of a tool call started without waiting for its result. */
public record AgentTask(String id, ToolId tool, long startedAtMillis, long elapsedMillis, boolean complete,
                        StopRequestStatus lastStopRequest) {
}
