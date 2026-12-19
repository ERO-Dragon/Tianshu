package com.rheinmetal.tianshu.api.capability;

import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.api.entity.ActorRef;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * A published workflow: the public contract around a set of nodes.
 *
 * <p>A plan is <strong>data</strong>, and that is the whole safety story of the channel: what it accepts, which nodes it
 * runs, where each argument comes from and what it returns are all readable without executing anything. Adding
 * parameters, references and outputs kept that property — the executor still has no plan-specific code, and a provider
 * still publishes no way to borrow its authority.</p>
 *
 * <p>Compatibility: the constructors that predate inputs and outputs remain, and a declaration without them behaves
 * exactly as before (no parameters, no result fields). A step list stays a linear plan; the names, references and
 * update clauses are what the executor needs to bind data, and nothing else changes shape.</p>
 */
public record WorkflowDeclaration(
        CapabilityId id,
        String description,
        List<WorkflowInput> inputs,
        List<WorkflowStep> steps,
        Map<String, WorkflowValue> outputs,
        int expectedSeconds,
        boolean changesWorld,
        ActorRef.Kind actorKind,
        List<WorkflowEventRule> events,
        List<WorkflowEventStream> eventStreams
) {

    public WorkflowDeclaration {
        Objects.requireNonNull(actorKind, "actorKind");
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(description, "description");
        if (description.isBlank()) {
            throw new IllegalArgumentException("a workflow needs a description: it is what the model reads");
        }
        inputs = inputs == null ? List.of() : List.copyOf(inputs);
        steps = steps == null ? List.of() : List.copyOf(steps);
        if (steps.isEmpty()) {
            throw new IllegalArgumentException("workflow " + id + " declares no steps");
        }
        if (expectedSeconds < 0) {
            throw new IllegalArgumentException("workflow " + id + " declares a negative cost");
        }
        steps = named(steps);
        outputs = outputs == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(outputs));
        events = events == null ? List.of() : List.copyOf(events);
        eventStreams = eventStreams == null ? List.of() : List.copyOf(eventStreams);
        WorkflowValidator.validate(id, inputs, steps, outputs, events, eventStreams);
    }

    public WorkflowDeclaration(CapabilityId id, String description, List<WorkflowInput> inputs,
                               List<WorkflowStep> steps, Map<String, WorkflowValue> outputs, int expectedSeconds,
                               boolean changesWorld, ActorRef.Kind actorKind) {
        this(id, description, inputs, steps, outputs, expectedSeconds, changesWorld, actorKind, List.of());
    }

    public WorkflowDeclaration(CapabilityId id, String description, List<WorkflowInput> inputs,
                               List<WorkflowStep> steps, Map<String, WorkflowValue> outputs, int expectedSeconds,
                               boolean changesWorld, ActorRef.Kind actorKind, List<WorkflowEventRule> events) {
        this(id, description, inputs, steps, outputs, expectedSeconds, changesWorld, actorKind, events, List.of());
    }

    public WorkflowDeclaration(CapabilityId id, String description, List<WorkflowStep> steps,
                               int expectedSeconds, boolean changesWorld) {
        this(id, description, List.of(), steps, Map.of(), expectedSeconds, changesWorld, ActorRef.Kind.PLAYER);
    }

    /** A plan that returns fields but takes no arguments. */
    public WorkflowDeclaration(CapabilityId id, String description, List<WorkflowStep> steps,
                               Map<String, WorkflowValue> outputs, int expectedSeconds, boolean changesWorld) {
        this(id, description, List.of(), steps, outputs, expectedSeconds, changesWorld, ActorRef.Kind.PLAYER);
    }

    public WorkflowDeclaration(CapabilityId id, String description, List<WorkflowInput> inputs,
                               List<WorkflowStep> steps, Map<String, WorkflowValue> outputs, int expectedSeconds,
                               boolean changesWorld) {
        this(id, description, inputs, steps, outputs, expectedSeconds, changesWorld, ActorRef.Kind.PLAYER);
    }

    public WorkflowDeclaration(CapabilityId id, String description, List<WorkflowStep> steps,
                               int expectedSeconds, boolean changesWorld, ActorRef.Kind actorKind) {
        this(id, description, List.of(), steps, Map.of(), expectedSeconds, changesWorld, actorKind);
    }

    /** How many steps the plan has — for a linear plan this is also the number of transitions. */
    public int stepCount() {
        return steps.size();
    }

    /** The declared inputs, in the order they were written: the tool schema keeps that order. */
    public List<WorkflowInput> inputList() {
        return inputs;
    }

    /** The public result fields, in declaration order. */
    public Map<String, WorkflowValue> outputMap() {
        return outputs;
    }

    /**
     * One entry for a node by name.
     *
     * @throws IllegalArgumentException when no node has that name — a caller asking by name has a typo, and answering
     *                                  {@code null} would turn it into a plan that quietly does nothing
     */
    public WorkflowStep node(String name) {
        return steps.stream().filter(step -> step.name().equals(name)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("workflow " + id + " has no node named '" + name + "'"));
    }

    /** The argument schema these inputs add up to, as the tool advertises it. */
    public JsonObject argsSchema() {
        JsonObject properties = new JsonObject();
        com.google.gson.JsonArray required = new com.google.gson.JsonArray();
        for (WorkflowInput input : inputs) {
            properties.add(input.name(), input.schema());
            if (input.required()) {
                required.add(input.name());
            }
        }
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        schema.add("properties", properties);
        if (!required.isEmpty()) {
            schema.add("required", required);
        }
        schema.addProperty("additionalProperties", false);
        return schema;
    }

    /** Steps without a written name get one from their position, so every node is addressable. */
    private static List<WorkflowStep> named(List<WorkflowStep> steps) {
        List<WorkflowStep> result = new ArrayList<>(steps.size());
        for (int index = 0; index < steps.size(); index++) {
            WorkflowStep step = steps.get(index);
            String name = step.name().isBlank() ? "step" + (index + 1) : step.name();
            result.add(name.equals(step.name()) ? step : step.withName(name));
        }
        return List.copyOf(result);
    }
}
