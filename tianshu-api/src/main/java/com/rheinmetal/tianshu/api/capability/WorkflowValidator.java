package com.rheinmetal.tianshu.api.capability;

import java.util.ArrayDeque;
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
                         Map<String, WorkflowValue> outputs) {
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
        if (routed) {
            for (WorkflowStep step : steps) {
                if (!step.routed()) {
                    throw problem(id, "declares routes for some nodes but not '" + step.name()
                            + "': a plan is either linear or routed, not both");
                }
                if (!step.routes().get(step.routes().size() - 1).unconditional()) {
                    throw problem(id, "ends node '" + step.name() + "' on a conditional route: the last route has to be"
                            + " the fallback, or a plan can silently fall off its own graph");
                }
            }
            for (WorkflowStep step : steps) {
                for (WorkflowRoute route : step.routes()) {
                    if (!route.ends() && !nodeIndex.containsKey(route.to())) {
                        throw problem(id, "routes node '" + step.name() + "' to '" + route.to()
                                + "', which does not exist");
                    }
                }
            }
            for (WorkflowStep step : steps) {
                if (!step.skipTo().isEmpty() && !nodeIndex.containsKey(step.skipTo())) {
                    throw problem(id, "guards node '" + step.name() + "' with a jump to '" + step.skipTo()
                            + "', which does not exist");
                }
            }
            requireAPathToTheEnd(id, steps, nodeIndex);
        }

        // What a value name is, and when it can be read, tracked node by node in declaration order.
        Set<String> localsWritten = new LinkedHashSet<>();
        for (int index = 0; index < steps.size(); index++) {
            WorkflowStep step = steps.get(index);
            for (Map.Entry<String, WorkflowValue> entry : step.args().entrySet()) {
                checkValue(id, entry.getValue(), "node '" + step.name() + "' argument '" + entry.getKey() + "'",
                        inputNames, nodeIndex, index, localsWritten);
            }
            for (Map.Entry<String, WorkflowValue> entry : step.update().entrySet()) {
                // An update runs after its own node answered, so reading that node's result here is the normal case,
                // not a reference into the future.
                checkValue(id, entry.getValue(), "node '" + step.name() + "' writes '" + entry.getKey() + "'",
                        inputNames, nodeIndex, index + 1, localsWritten);
                localsWritten.add(entry.getKey());
            }

            if (step.watched() && step.skipTo().isEmpty()) {
                throw problem(id, "watches node '" + step.name() + "' but names nowhere to go when the watch fires");
            }

            for (WorkflowValue value : step.guard().values()) {
                // A guard is decided before the node runs, so it may only read what exists at that point.
                checkValue(id, value, "node '" + step.name() + "' guard", inputNames, nodeIndex, index,
                        localsWritten);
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

    /** Walk the graph from the entry: every node that can be reached has to be able to reach an end. */
    private static void requireAPathToTheEnd(CapabilityId id, List<WorkflowStep> steps,
                                             Map<String, Integer> nodeIndex) {
        boolean anyEnd = steps.stream().flatMap(step -> step.routes().stream()).anyMatch(WorkflowRoute::ends);
        if (!anyEnd) {
            throw problem(id, "has no route to the end: a plan that cannot finish is a loop, not a workflow");
        }
        // Forward reachability from the entry, then backward reachability from the ends: a node in neither set can
        // never be part of a run that finishes, and a declaration that ships one is a mistake worth naming.
        Set<Integer> forward = new HashSet<>();
        ArrayDeque<Integer> pending = new ArrayDeque<>();
        pending.add(0);
        while (!pending.isEmpty()) {
            int at = pending.poll();
            if (!forward.add(at)) {
                continue;
            }
            for (WorkflowRoute route : steps.get(at).routes()) {
                if (!route.ends()) {
                    pending.add(nodeIndex.get(route.to()));
                }
            }
            // A guard is a third way into a node: when it does not hold the run jumps to the node it names.
            String skipTo = steps.get(at).skipTo();
            if (!skipTo.isEmpty()) {
                pending.add(nodeIndex.get(skipTo));
            }
        }
        Set<Integer> backward = new HashSet<>();
        ArrayDeque<Integer> back = new ArrayDeque<>();
        for (int at = 0; at < steps.size(); at++) {
            if (steps.get(at).routes().stream().anyMatch(WorkflowRoute::ends)) {
                back.add(at);
            }
        }
        backward.addAll(back);
        boolean grew = true;
        while (grew) {
            grew = false;
            for (int at = 0; at < steps.size(); at++) {
                if (backward.contains(at)) {
                    continue;
                }
                for (WorkflowRoute route : steps.get(at).routes()) {
                    if (!route.ends() && backward.contains(nodeIndex.get(route.to()))) {
                        backward.add(at);
                        grew = true;
                        break;
                    }
                }
                if (!backward.contains(at) && !steps.get(at).skipTo().isEmpty()
                        && backward.contains(nodeIndex.get(steps.get(at).skipTo()))) {
                    backward.add(at);
                    grew = true;
                }
            }
        }
        for (int at = 0; at < steps.size(); at++) {
            if (forward.contains(at) && !backward.contains(at)) {
                throw problem(id, "can reach node '" + steps.get(at).name()
                        + "' but that node can never reach the end");
            }
            if (!forward.contains(at)) {
                throw problem(id, "declares node '" + steps.get(at).name()
                        + "', which nothing routes to: a plan that names a node has to reach it");
            }
        }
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