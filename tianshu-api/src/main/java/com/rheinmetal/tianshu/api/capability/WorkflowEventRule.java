package com.rheinmetal.tianshu.api.capability;

import com.rheinmetal.tianshu.protocol.payload.WorldEventPayload;

import java.util.Objects;
import java.util.function.Predicate;

/** An event-triggered transition. The entity UUID comes from a public workflow input.
 * The predicate reads the supplied immutable payload only and must return promptly. */
public record WorkflowEventRule(String node, String eventType, String entityInput, String destination,
                                Predicate<WorldEventPayload> condition, NodeWatch initialQuery, String captureLocal) {
    public WorkflowEventRule {
        node = Objects.requireNonNull(node).trim();
        if (Objects.requireNonNull(eventType).isBlank() || Objects.requireNonNull(entityInput).isBlank()
                || Objects.requireNonNull(destination).isBlank()) {
            throw new IllegalArgumentException("an event rule needs an event, an entity input and a destination");
        }
        Objects.requireNonNull(condition);
        if (captureLocal != null && captureLocal.isBlank()) {
            throw new IllegalArgumentException("an event capture needs a local name");
        }
    }

    public WorkflowEventRule(String node, String eventType, String entityInput, String destination,
                             Predicate<WorldEventPayload> condition, NodeWatch initialQuery) {
        this(node, eventType, entityInput, destination, condition, initialQuery, null);
    }

    public static WorkflowEventRule duringRun(String event, String entityInput, String destination,
                                              Predicate<WorldEventPayload> condition) {
        return new WorkflowEventRule("", event, entityInput, destination, condition, null);
    }

    public WorkflowEventRule during(String nodeName) {
        return new WorkflowEventRule(nodeName, eventType, entityInput, destination, condition, initialQuery, captureLocal);
    }

    /** The read-only query receives its declared arguments and the same entity input as the workflow. */
    public WorkflowEventRule initially(NodeWatch query) {
        return new WorkflowEventRule(node, eventType, entityInput, destination, condition,
                Objects.requireNonNull(query), captureLocal);
    }

    /**
     * Write the trigger to this local when the executor takes the transition. An EVENT carries the fields of
     * {@link WorldEventPayload}. An INITIAL_QUERY carries the probe's result under {@code result}.
     * Each subsequent transition into the same local replaces its previous value.
     */
    public WorkflowEventRule captureAs(String local) {
        return new WorkflowEventRule(node, eventType, entityInput, destination, condition, initialQuery,
                Objects.requireNonNull(local, "local"));
    }
}
