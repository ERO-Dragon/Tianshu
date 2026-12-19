package com.rheinmetal.tianshu.api.capability;

import com.rheinmetal.tianshu.protocol.payload.WorldEventPayload;

import java.util.Objects;
import java.util.function.Predicate;

/** A bounded, record-only observation that never changes the workflow cursor. */
public record WorkflowEventStream(String node, String eventType, String entityInput,
                                  Predicate<WorldEventPayload> condition, String local, int capacity) {
    public static final int DEFAULT_CAPACITY = 64;
    public static final int MAX_CAPACITY = 1_024;
    /** Maximum estimated JSON payload retained by one stream, independent of its entry count. */
    public static final int MAX_RETAINED_BYTES = 1_048_576;

    public WorkflowEventStream {
        node = Objects.requireNonNull(node, "node").trim();
        eventType = requireText(eventType, "eventType");
        entityInput = requireText(entityInput, "entityInput");
        condition = Objects.requireNonNull(condition, "condition");
        local = requireText(local, "local");
        if (capacity <= 0 || capacity > MAX_CAPACITY) {
            throw new IllegalArgumentException("event stream capacity must be between 1 and " + MAX_CAPACITY);
        }
    }

    public WorkflowEventStream(String node, String eventType, String entityInput,
                               Predicate<WorldEventPayload> condition, String local) {
        this(node, eventType, entityInput, condition, local, DEFAULT_CAPACITY);
    }

    public static WorkflowEventStream duringRun(String event, String entityInput, String local,
                                                Predicate<WorldEventPayload> condition) {
        return new WorkflowEventStream("", event, entityInput, condition, local, DEFAULT_CAPACITY);
    }

    public WorkflowEventStream during(String nodeName) {
        return new WorkflowEventStream(nodeName, eventType, entityInput, condition, local, capacity);
    }

    public WorkflowEventStream withCapacity(int entries) {
        return new WorkflowEventStream(node, eventType, entityInput, condition, local, entries);
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("event stream " + name + " must not be blank");
        }
        return value.trim();
    }
}
