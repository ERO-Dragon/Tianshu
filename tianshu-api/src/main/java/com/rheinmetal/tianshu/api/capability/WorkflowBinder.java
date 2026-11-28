package com.rheinmetal.tianshu.api.capability;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Turns declarations into the values a node is called with.
 *
 * <p>Two moments, two kinds of check. <strong>Inputs</strong> are bound once, before the first node is dispatched, so a
 * call with a missing or mistyped argument is refused while the world is still untouched. <strong>Fields</strong> are
 * read when the consuming node is about to run: a capability's result shape only exists once it has answered, so the
 * check there is the honest one — the field is present and it can be turned into the value the node needs. Either way
 * the message names the source and the consumer, not just "binding failed".</p>
 */
final class WorkflowBinder {

    private WorkflowBinder() {
    }

    /** A binding that cannot be satisfied; the run reports it with the node it belonged to. */
    static final class BindingException extends RuntimeException {
        BindingException(String message) {
            super(message);
        }
    }

    /** Reads the caller's arguments into the run, applying defaults and refusing what does not fit. */
    static JsonObject bindInputs(WorkflowDeclaration plan, JsonObject args) {
        JsonObject bound = new JsonObject();
        Set<String> remaining = new HashSet<>(args.keySet());
        for (WorkflowInput input : plan.inputList()) {
            JsonElement value;
            try {
                value = input.take(args);
            } catch (IllegalArgumentException refused) {
                throw new BindingException(refused.getMessage());
            }
            remaining.remove(input.name());
            if (value != null) {
                bound.add(input.name(), value);
            }
        }
        if (!remaining.isEmpty()) {
            throw new BindingException("undeclared workflow arguments " + remaining);
        }
        return bound;
    }

    /** Resolves one node's argument list, reading inputs, earlier results and local state. */
    static JsonObject resolve(WorkflowStep step, WorkflowRunState state) {
        JsonObject args = new JsonObject();
        for (Map.Entry<String, WorkflowValue> entry : step.args().entrySet()) {
            args.add(entry.getKey(), valueOf(step, entry.getKey(), entry.getValue(), state));
        }
        return args;
    }

    /** Applies a node's {@code update} clause to local state, after its result is recorded. */
    static void applyUpdate(WorkflowStep step, WorkflowRunState state) {
        for (Map.Entry<String, WorkflowValue> entry : step.update().entrySet()) {
            state.putLocal(entry.getKey(), valueOf(step, entry.getKey(), entry.getValue(), state));
        }
    }

    /** Builds the public result of a finished run from its declared output fields. */
    static JsonObject outputs(WorkflowDeclaration plan, WorkflowRunState state, boolean partial) {
        JsonObject outputs = new JsonObject();
        for (Map.Entry<String, WorkflowValue> entry : plan.outputMap().entrySet()) {
            try {
                outputs.add(entry.getKey(), valueOf(null, entry.getKey(), entry.getValue(), state));
            } catch (BindingException absent) {
                if (!partial) {
                    throw absent;
                }
            }
        }
        return outputs;
    }

    /**
     * Evaluates one route condition at the moment its node has finished.
     *
     * <p>Both sides are bound exactly like node arguments, so a condition can compare a local counter with a constant
     * and nothing else. Numbers compare as numbers, everything else as text; a comparison that cannot be made is a
     * failure that names the node, not a quiet {@code false} that would send the plan down the wrong branch.</p>
     */
    static boolean test(WorkflowCondition condition, WorkflowStep step, WorkflowRunState state) {
        if (condition instanceof WorkflowCondition.Always) {
            return true;
        }
        WorkflowCondition.Compare compare = (WorkflowCondition.Compare) condition;
        JsonElement left = valueOf(step, "route left", compare.left(), state);
        JsonElement right = valueOf(step, "route right", compare.right(), state);
        String consumer = "node '" + step.name() + "' route " + compare.op().wire();
        int comparison = compare(left, right, consumer);
        return switch (compare.op()) {
            case EQ -> comparison == 0;
            case NE -> comparison != 0;
            case LT -> comparison < 0;
            case LE -> comparison <= 0;
            case GT -> comparison > 0;
            case GE -> comparison >= 0;
        };
    }

    private static int compare(JsonElement left, JsonElement right, String consumer) {
        if (left.isJsonObject() || left.isJsonArray() || right.isJsonObject() || right.isJsonArray()) {
            throw new BindingException(consumer + " requires scalar values");
        }
        BigDecimal leftNumber = numberOf(left, consumer);
        BigDecimal rightNumber = numberOf(right, consumer);
        if (leftNumber != null && rightNumber != null) {
            return leftNumber.compareTo(rightNumber);
        }
        if (leftNumber == null ^ rightNumber == null) {
            throw new BindingException(consumer + " compares a number with " + (leftNumber == null ? left : right)
                    + "; both sides have to be the same kind");
        }
        return textOf(left).compareTo(textOf(right));
    }

    private static BigDecimal numberOf(JsonElement value, String consumer) {
        if (value == null || !value.isJsonPrimitive()) {
            return null;
        }
        if (value.getAsJsonPrimitive().isNumber()) {
            try {
                return value.getAsBigDecimal();
            } catch (NumberFormatException invalid) {
                throw new BindingException(consumer + " requires finite numbers");
            }
        }
        if (value.getAsJsonPrimitive().isBoolean()) {
            return value.getAsBoolean() ? BigDecimal.ONE : BigDecimal.ZERO;
        }
        return null;
    }

    private static String textOf(JsonElement value) {
        return value == null || value.isJsonNull() ? "" : value.getAsString();
    }
    private static JsonElement valueOf(WorkflowStep step, String argument, WorkflowValue value,
                                       WorkflowRunState state) {
        String consumer = step == null ? "output '" + argument + "'" : "node '" + step.name() + "' argument '" + argument + "'";
        if (value instanceof WorkflowValue.Literal literal) {
            return literal.value();
        }
        if (value instanceof WorkflowValue.FromInput fromInput) {
            JsonElement found = state.input(fromInput.input());
            if (found == null) {
                throw new BindingException(consumer + " reads input '" + fromInput.input()
                        + "', which this run did not receive");
            }
            return found.deepCopy();
        }
        if (value instanceof WorkflowValue.FromLocal fromLocal) {
            JsonElement found = state.local(fromLocal.local());
            if (found == null) {
                throw new BindingException(consumer + " reads local '" + fromLocal.local()
                        + "', which has no value yet");
            }
            return found.deepCopy();
        }
        WorkflowValue.FromNode fromNode = (WorkflowValue.FromNode) value;
        JsonObject result = state.nodeResult(fromNode.node());
        if (result == null) {
            throw new BindingException(consumer + " reads node '" + fromNode.node()
                    + "', which has not finished in this run");
        }
        JsonElement found = result;
        StringBuilder walked = new StringBuilder();
        for (String segment : fromNode.path()) {
            if (!walked.isEmpty()) {
                walked.append('.');
            }
            walked.append(segment);
            if (found.isJsonArray()) {
                int index;
                try {
                    index = Integer.parseInt(segment);
                } catch (NumberFormatException notAnIndex) {
                    throw new BindingException(consumer + " reads '" + walked + "' of node '" + fromNode.node()
                            + "', but that is a list: " + describePath(fromNode));
                }
                if (index < 0 || index >= found.getAsJsonArray().size()) {
                    throw new BindingException(consumer + " reads '" + walked + "' of node '" + fromNode.node()
                            + "', which has " + found.getAsJsonArray().size() + " entries: " + describePath(fromNode));
                }
                found = found.getAsJsonArray().get(index);
            } else if (found.isJsonObject()) {
                JsonElement field = found.getAsJsonObject().get(segment);
                if (field == null) {
                    throw new BindingException(consumer + " reads '" + walked + "' of node '" + fromNode.node()
                            + "', which its result does not have (it answered "
                            + found.getAsJsonObject().keySet() + ")");
                }
                found = field;
            } else {
                throw new BindingException(consumer + " reads '" + walked + "' of node '" + fromNode.node()
                        + "', but the value before it is not an object or a list: " + describePath(fromNode));
            }
        }
        return found.deepCopy();
    }

    private static String describePath(WorkflowValue.FromNode fromNode) {
        return fromNode.node() + "." + String.join(".", fromNode.path());
    }
}
