package com.rheinmetal.tianshu.api.capability;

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
 * ran earlier, an output is produced by the time the plan ends. That is deliberately the whole static check — a
 * capability's result shape is only known when it answers, so field-level checking happens at bind time and the message
 * names both the field and the node that consumes it. Promising field types at install time would mean every
 * capability publishing a field schema, and this pass would stop catching the mistakes that actually happen.</p>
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

        // What a value name is, and when it can be read, tracked node by node in declaration order.
        Set<String> localsWritten = new LinkedHashSet<>();
        for (int index = 0; index < steps.size(); index++) {
            WorkflowStep step = steps.get(index);
            for (Map.Entry<String, WorkflowValue> entry : step.args().entrySet()) {
                String consumer = "node '" + step.name() + "' argument '" + entry.getKey() + "'";
                checkValue(id, entry.getValue(), consumer, inputNames, nodeIndex, index, localsWritten);
            }
            for (Map.Entry<String, WorkflowValue> entry : step.update().entrySet()) {
                String consumer = "node '" + step.name() + "' writes '" + entry.getKey() + "'";
                // An update runs after its own node answered, so reading that node's result here is the normal case,
                // not a reference into the future.
                checkValue(id, entry.getValue(), consumer, inputNames, nodeIndex, index + 1, localsWritten);
                localsWritten.add(entry.getKey());
            }
        }
        for (Map.Entry<String, WorkflowValue> entry : outputs.entrySet()) {
            checkValue(id, entry.getValue(), "output '" + entry.getKey() + "'", inputNames, nodeIndex,
                    steps.size(), localsWritten);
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