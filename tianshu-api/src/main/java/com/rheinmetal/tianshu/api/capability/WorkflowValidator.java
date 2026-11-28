package com.rheinmetal.tianshu.api.capability;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Checks a declaration before anything runs.
 *
 * <p>Everything here is answerable from the declaration alone: names are unique, a reference points at something that
 * ran earlier, an output is produced by the time the plan ends, and a routed plan can actually reach its end. That is
 * deliberately the whole static check — a capability's result shape is only known when it answers, so field-level
 * checking happens at bind time and the message names both the field and the node that consumes it. Promising field
 * types at install time would mean every capability publishing a field schema, and this pass would stop catching the
 * mistakes that actually happen.</p>
 *
 * <p>A failure names the node and the reference, because the person reading it is the provider who wrote the plan.</p>
 */
final class WorkflowValidator {

    private WorkflowValidator() {
    }

    static void validate(CapabilityId id, List<WorkflowInput> inputs, List<WorkflowStep> steps,
                         Map<String, WorkflowValue> outputs, List<WorkflowEventRule> events) {
        Set<String> inputNames = new HashSet<>();
        for (WorkflowInput input : inputs) {
            if (!inputNames.add(input.name())) {
                throw problem(id, "declares the input '" + input.name() + "' twice");
            }
        }

        Map<String, Integer> nodeIndex = new LinkedHashMap<>();
        for (int index = 0; index < steps.size(); index++) {
            WorkflowStep step = steps.get(index);
            if (nodeIndex.put(step.name(), index) != null) {
                throw problem(id, "has two nodes named '" + step.name() + "'");
            }
        }

        // Either the plan is a list or it is a graph: mixing the two makes "where does this go next" unanswerable.
        boolean routed = steps.stream().anyMatch(WorkflowStep::routed);
        for (var rule : events) {
            boolean entityInput = inputs.stream().anyMatch(input -> input.name().equals(rule.entityInput())
                    && input.type() == WorkflowInput.Type.TEXT && (input.required() || input.defaultValue() != null));
            if (!entityInput || !nodeIndex.containsKey(rule.destination())
                    || (!rule.node().isEmpty() && !nodeIndex.containsKey(rule.node()))) {
                throw problem(id, "invalid input, scope or destination in event rule for " + rule.eventType());
            }
        }
        requireValidPaths(id, steps, nodeIndex, routed, events);

        // What a value name is, and when it can be read, tracked node by node in declaration order.
        Set<String> localsWritten = new LinkedHashSet<>();
        for (int index = 0; index < steps.size(); index++) {
            WorkflowStep step = steps.get(index);
            for (Map.Entry<String, WorkflowValue> entry : step.args().entrySet()) {
                checkValue(id, entry.getValue(), "node '" + step.name() + "' argument '" + entry.getKey() + "'",
                        inputNames, nodeIndex, index, localsWritten);
            }
            for (WorkflowValue value : step.guard().values()) {
                // A guard is decided before the node runs, so it may only read what exists at that point.
                checkValue(id, value, "node '" + step.name() + "' guard", inputNames, nodeIndex, index,
                        localsWritten);
            }
            for (Map.Entry<String, WorkflowValue> entry : step.update().entrySet()) {
                // An update runs after its own node answered, so reading that node's result here is the normal case,
                // not a reference into the future.
                checkValue(id, entry.getValue(), "node '" + step.name() + "' writes '" + entry.getKey() + "'",
                        inputNames, nodeIndex, index + 1, localsWritten);
                localsWritten.add(entry.getKey());
            }

            for (WorkflowRoute route : step.routes()) {
                for (WorkflowValue value : route.values()) {
                    // Same reasoning as an update: the route is decided once the node has finished.
                    checkValue(id, value, "node '" + step.name() + "' route condition", inputNames, nodeIndex,
                            index + 1, localsWritten);
                }
            }
        }
        for (Map.Entry<String, WorkflowValue> entry : outputs.entrySet()) {
            checkValue(id, entry.getValue(), "output '" + entry.getKey() + "'", inputNames, nodeIndex,
                    steps.size(), localsWritten);
        }
    }

    /** The extra vertex represents normal termination, including a guard that exits the workflow. */
    private static void requireValidPaths(CapabilityId id, List<WorkflowStep> steps, Map<String, Integer> indices,
                                          boolean routed, List<WorkflowEventRule> events) {
        int end = steps.size();
        Map<Integer, List<Integer>> next = new HashMap<>();
        Map<Integer, List<Integer>> previous = new HashMap<>();
        for (int at = 0; at < end; at++) {
            WorkflowStep step = steps.get(at);
            List<Integer> targets = new ArrayList<>();
            if (routed) {
                if (!step.routed()) {
                    throw problem(id, "a plan is either linear or routed: no routes on '" + step.name() + "'");
                }
                for (int i = 0; i < step.routes().size(); i++) {
                    WorkflowRoute route = step.routes().get(i);
                    if (route.unconditional() != (i == step.routes().size() - 1)) {
                        throw problem(id, "node '" + step.name() + "' needs exactly one final fallback");
                    }
                    targets.add(destination(id, step, route.to(), indices));
                }
            } else {
                targets.add(at + 1);
            }
            if (step.watched() && step.skipTo().isEmpty()) {
                throw problem(id, "watches node '" + step.name() + "' but names nowhere to go");
            }
            if (step.guarded() || step.watched()) {
                targets.add(destination(id, step, step.skipTo(), indices));
            }
            for (var rule : events) {
                if (rule.node().isEmpty() || rule.node().equals(step.name())) {
                    targets.add(indices.get(rule.destination()));
                }
            }
            next.put(at, targets);
            for (int target : targets) {
                previous.computeIfAbsent(target, ignored -> new ArrayList<>()).add(at);
            }
        }
        Set<Integer> reachable = reachableFrom(0, next);
        Set<Integer> canEnd = reachableFrom(end, previous);
        for (int at = 0; at < end; at++) {
            if (!reachable.contains(at)) {
                throw problem(id, "declares unreachable node '" + steps.get(at).name() + "'");
            }
            if (!canEnd.contains(at)) {
                throw problem(id, "node '" + steps.get(at).name() + "' has no route to the end");
            }
        }
    }

    private static int destination(CapabilityId id, WorkflowStep step, String name, Map<String, Integer> indices) {
        if (name.isEmpty()) {
            return indices.size();
        }
        Integer index = indices.get(name);
        if (index == null) {
            throw problem(id, "routes node '" + step.name() + "' to '" + name + "', which does not exist");
        }
        return index;
    }

    private static Set<Integer> reachableFrom(int start, Map<Integer, List<Integer>> edges) {
        Set<Integer> seen = new HashSet<>();
        ArrayDeque<Integer> pending = new ArrayDeque<>();
        pending.add(start);
        while (!pending.isEmpty()) {
            int at = pending.remove();
            if (seen.add(at)) {
                pending.addAll(edges.getOrDefault(at, List.of()));
            }
        }
        return seen;
    }

    private static void checkValue(CapabilityId id, WorkflowValue value, String consumer, Set<String> inputNames,
                                   Map<String, Integer> nodeIndex, int consumerIndex, Set<String> localsWritten) {
        if (value.inputName() != null && !inputNames.contains(value.inputName())) {
            throw problem(id, "reads input '" + value.inputName() + "' (" + consumer
                    + "), which it does not declare");
        }
        if (value.nodeName() != null) {
            Integer index = nodeIndex.get(value.nodeName());
            if (index == null) {
                throw problem(id, "reads node '" + value.nodeName() + "' (" + consumer + "), which does not exist");
            }
            if (index >= consumerIndex) {
                throw problem(id, "reads node '" + value.nodeName() + "' (" + consumer
                        + "), which does not run before it");
            }
        }
        if (value.localName() != null && !localsWritten.contains(value.localName())) {
            throw problem(id, "reads local '" + value.localName() + "' (" + consumer
                    + "), which nothing has written yet");
        }
    }

    private static IllegalArgumentException problem(CapabilityId id, String message) {
        return new IllegalArgumentException("workflow " + id + " " + message);
    }
}