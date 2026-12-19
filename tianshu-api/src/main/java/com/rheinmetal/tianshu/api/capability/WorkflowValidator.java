package com.rheinmetal.tianshu.api.capability;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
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
                         Map<String, WorkflowValue> outputs, List<WorkflowEventRule> events,
                         List<WorkflowEventStream> eventStreams) {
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
            boolean entityInput = hasEntityInput(inputs, rule.entityInput());
            if (!entityInput || !nodeIndex.containsKey(rule.destination())
                    || (!rule.node().isEmpty() && !nodeIndex.containsKey(rule.node()))) {
                throw problem(id, "invalid input, scope or destination in event rule for " + rule.eventType());
            }
        }
        Set<String> streamLocals = new HashSet<>();
        for (var stream : eventStreams) {
            if (!hasEntityInput(inputs, stream.entityInput())
                    || (!stream.node().isEmpty() && !nodeIndex.containsKey(stream.node()))) {
                throw problem(id, "invalid input or scope in event stream for " + stream.eventType());
            }
            if (!streamLocals.add(stream.local())) {
                throw problem(id, "declares event stream local '" + stream.local() + "' twice");
            }
        }
        Set<String> localNames = new HashSet<>();
        steps.forEach(step -> localNames.addAll(step.update().keySet()));
        events.stream().map(WorkflowEventRule::captureLocal).filter(java.util.Objects::nonNull)
                .forEach(localNames::add);
        for (String local : streamLocals) {
            if (localNames.contains(local)) {
                throw problem(id, "event stream local '" + local + "' conflicts with another local write");
            }
            localNames.add(local);
        }
        WorkflowGraph graph = graph(id, steps, nodeIndex, routed, events);
        Map<Integer, Set<String>> assigned = requireValidPaths(id, steps, graph, streamLocals);

        // Check references exist here. Definite assignment is checked against every graph path below.
        for (int index = 0; index < steps.size(); index++) {
            WorkflowStep step = steps.get(index);
            for (Map.Entry<String, WorkflowValue> entry : step.args().entrySet()) {
                checkValue(id, entry.getValue(), "node '" + step.name() + "' argument '" + entry.getKey() + "'",
                        inputNames, nodeIndex, index, localNames);
            }
            for (WorkflowValue value : step.guard().values()) {
                // A guard is decided before the node runs, so it may only read what exists at that point.
                checkValue(id, value, "node '" + step.name() + "' guard", inputNames, nodeIndex, index,
                        localNames);
            }
            for (Map.Entry<String, WorkflowValue> entry : step.update().entrySet()) {
                // An update runs after its own node answered, so reading that node's result here is the normal case,
                // not a reference into the future.
                checkValue(id, entry.getValue(), "node '" + step.name() + "' writes '" + entry.getKey() + "'",
                        inputNames, nodeIndex, index + 1, localNames);
            }

            for (WorkflowRoute route : step.routes()) {
                for (WorkflowValue value : route.values()) {
                    // Same reasoning as an update: the route is decided once the node has finished.
                    checkValue(id, value, "node '" + step.name() + "' route condition", inputNames, nodeIndex,
                            index + 1, localNames);
                }
            }
        }
        for (Map.Entry<String, WorkflowValue> entry : outputs.entrySet()) {
            checkValue(id, entry.getValue(), "output '" + entry.getKey() + "'", inputNames, nodeIndex,
                    steps.size(), localNames);
        }
        requireDefiniteLocals(id, steps, outputs, graph, assigned);
    }

    private record Edge(int target, Set<String> writes) {}

    private record WorkflowGraph(int end, int start, Map<Integer, List<Edge>> next,
                                 Map<Integer, List<Integer>> previous) {}

    private static boolean hasEntityInput(List<WorkflowInput> inputs, String name) {
        return inputs.stream().anyMatch(input -> input.name().equals(name)
                && input.type() == WorkflowInput.Type.TEXT && (input.required() || input.defaultValue() != null));
    }

    /** Build control-flow edges with the locals assigned by each kind of transition. */
    private static WorkflowGraph graph(CapabilityId id, List<WorkflowStep> steps, Map<String, Integer> indices,
                                       boolean routed, List<WorkflowEventRule> events) {
        int end = steps.size();
        int start = end + 1;
        Map<Integer, List<Edge>> next = new HashMap<>();
        for (int at = 0; at < end; at++) {
            WorkflowStep step = steps.get(at);
            List<Integer> normalTargets = new ArrayList<>();
            if (routed) {
                if (!step.routed()) {
                    throw problem(id, "a plan is either linear or routed: no routes on '" + step.name() + "'");
                }
                for (int i = 0; i < step.routes().size(); i++) {
                    WorkflowRoute route = step.routes().get(i);
                    if (route.unconditional() != (i == step.routes().size() - 1)) {
                        throw problem(id, "node '" + step.name() + "' needs exactly one final fallback");
                    }
                    normalTargets.add(destination(id, step, route.to(), indices));
                }
            } else {
                normalTargets.add(at + 1);
            }
            if (step.watched() && step.skipTo().isEmpty()) {
                throw problem(id, "watches node '" + step.name() + "' but names nowhere to go");
            }
            for (var rule : events) {
                if (rule.node().isEmpty() || rule.node().equals(step.name())) {
                    next.computeIfAbsent(at, ignored -> new ArrayList<>()).add(
                            new Edge(indices.get(rule.destination()), capture(rule)));
                }
            }
            Set<String> writes = Set.copyOf(step.update().keySet());
            for (int target : normalTargets) {
                next.computeIfAbsent(at, ignored -> new ArrayList<>()).add(
                        new Edge(target, writes));
            }
            if (step.guarded() || step.watched()) {
                next.computeIfAbsent(at, ignored -> new ArrayList<>()).add(
                        new Edge(destination(id, step, step.skipTo(), indices), Set.of()));
            }
        }

        next.computeIfAbsent(start, ignored -> new ArrayList<>()).add(new Edge(0, Set.of()));
        for (var rule : events) {
            if (rule.node().isEmpty()) {
                next.get(start).add(new Edge(indices.get(rule.destination()), capture(rule)));
            }
        }

        Map<Integer, List<Integer>> previous = new HashMap<>();
        for (var entry : next.entrySet()) {
            for (Edge edge : entry.getValue()) {
                previous.computeIfAbsent(edge.target(), ignored -> new ArrayList<>()).add(entry.getKey());
            }
        }
        return new WorkflowGraph(end, start, next, previous);
    }

    private static Set<String> capture(WorkflowEventRule rule) {
        return rule.captureLocal() == null ? Set.of() : Set.of(rule.captureLocal());
    }

    private static Map<Integer, Set<String>> requireValidPaths(CapabilityId id, List<WorkflowStep> steps,
                                                                WorkflowGraph graph, Set<String> initialLocals) {
        Map<Integer, Set<String>> assigned = definitelyAssigned(graph, initialLocals);
        Set<Integer> canEnd = new HashSet<>();
        ArrayDeque<Integer> pending = new ArrayDeque<>();
        pending.add(graph.end());
        while (!pending.isEmpty()) {
            int at = pending.remove();
            if (canEnd.add(at)) {
                graph.previous().getOrDefault(at, List.of()).forEach(pending::add);
            }
        }
        for (int at = 0; at < steps.size(); at++) {
            if (!assigned.containsKey(at)) {
                throw problem(id, "declares unreachable node '" + steps.get(at).name() + "'");
            }
            if (!canEnd.contains(at)) {
                throw problem(id, "node '" + steps.get(at).name() + "' has no route to the end");
            }
        }
        return assigned;
    }

    /** Propagate the locals guaranteed on every path, intersecting at joins and across loop back-edges. */
    private static Map<Integer, Set<String>> definitelyAssigned(WorkflowGraph graph, Set<String> initialLocals) {
        Map<Integer, Set<String>> assigned = new HashMap<>();
        ArrayDeque<Integer> pending = new ArrayDeque<>();
        assigned.put(graph.start(), Set.copyOf(initialLocals));
        pending.add(graph.start());

        while (!pending.isEmpty()) {
            int source = pending.remove();
            for (Edge edge : graph.next().getOrDefault(source, List.of())) {
                Set<String> alongEdge = new HashSet<>(assigned.get(source));
                alongEdge.addAll(edge.writes());
                Set<String> current = assigned.get(edge.target());
                if (current == null) {
                    assigned.put(edge.target(), alongEdge);
                    pending.add(edge.target());
                } else if (!alongEdge.containsAll(current)) {
                    Set<String> intersection = new HashSet<>(current);
                    intersection.retainAll(alongEdge);
                    if (!intersection.equals(current)) {
                        assigned.put(edge.target(), intersection);
                        pending.add(edge.target());
                    }
                }
            }
        }
        return assigned;
    }

    private static void requireDefiniteLocals(CapabilityId id, List<WorkflowStep> steps,
                                              Map<String, WorkflowValue> outputs, WorkflowGraph graph,
                                              Map<Integer, Set<String>> assigned) {
        for (int index = 0; index < steps.size(); index++) {
            WorkflowStep step = steps.get(index);
            Set<String> available = new HashSet<>(assigned.getOrDefault(index, Set.of()));
            step.args().forEach((name, value) -> requireLocalAvailable(id, value,
                    "node '" + step.name() + "' argument '" + name + "'", available));
            step.guard().values().forEach(value -> requireLocalAvailable(id, value,
                    "node '" + step.name() + "' guard", available));
            for (Map.Entry<String, WorkflowValue> update : step.update().entrySet()) {
                requireLocalAvailable(id, update.getValue(), "node '" + step.name() + "' writes '"
                        + update.getKey() + "'", available);
                available.add(update.getKey());
            }
            step.routes().forEach(route -> route.values().forEach(value ->
                    requireLocalAvailable(id, value, "node '" + step.name() + "' route condition", available)));
        }
        Set<String> atEnd = assigned.getOrDefault(graph.end(), Set.of());
        outputs.forEach((name, value) -> requireLocalAvailable(id, value, "output '" + name + "'", atEnd));
    }

    private static void requireLocalAvailable(CapabilityId id, WorkflowValue value, String consumer,
                                              Set<String> available) {
        String local = value.localName();
        if (local != null && !available.contains(local)) {
            throw problem(id, "reads local '" + local + "' (" + consumer
                    + "), which is not assigned on every path to this point");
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

    private static void checkValue(CapabilityId id, WorkflowValue value, String consumer, Set<String> inputNames,
                                   Map<String, Integer> nodeIndex, int consumerIndex, Set<String> localNames) {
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
        if (value.localName() != null && !localNames.contains(value.localName())) {
            throw problem(id, "reads local '" + value.localName() + "' (" + consumer
                    + "), which no node update, event capture or event stream declares");
        }
    }

    private static IllegalArgumentException problem(CapabilityId id, String message) {
        return new IllegalArgumentException("workflow " + id + " " + message);
    }
}
