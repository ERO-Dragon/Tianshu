package com.rheinmetal.tianshu.api.capability;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.List;
import java.util.Objects;

/**
 * When one route is taken.
 *
 * <p>A condition is data, for the same reason a step is: the declaration has to be readable, checkable at install time
 * and comparable between two modules, and none of that survives arbitrary code. Two shapes cover what a plan needs to
 * branch on — "always" for the fallback, and a comparison between two values it already knows how to bind ({@code
 * {"left":{"$local":"harvested"},"op":"<","right":5}}). Anything more arithmetic belongs in a capability, which is
 * callable, publishable and testable.</p>
 */
public sealed interface WorkflowCondition {

    /** Nothing to decide: this route is the fallback. */
    record Always() implements WorkflowCondition {
    }

    /** How two values compare. */
    enum Op {
        EQ("=="),
        NE("!="),
        LT("<"),
        LE("<="),
        GT(">"),
        GE(">=");

        private final String wire;

        Op(String wire) {
            this.wire = wire;
        }

        String wire() {
            return wire;
        }

        static Op of(String spelling) {
            for (Op op : values()) {
                if (op.wire.equals(spelling) || op.name().equalsIgnoreCase(spelling)) {
                    return op;
                }
            }
            throw new IllegalArgumentException("unknown comparison '" + spelling + "'; use one of "
                    + List.of("==", "!=", "<", "<=", ">", ">="));
        }
    }

    /** {@code left op right}, both sides bound the same way a node argument is. */
    record Compare(WorkflowValue left, Op op, WorkflowValue right) implements WorkflowCondition {
        public Compare {
            Objects.requireNonNull(left, "left");
            Objects.requireNonNull(op, "op");
            Objects.requireNonNull(right, "right");
        }
    }

    static WorkflowCondition always() {
        return new Always();
    }

    static WorkflowCondition compare(WorkflowValue left, Op op, WorkflowValue right) {
        return new Compare(left, op, right);
    }

    /** The condition written as {@code {"left":…,"op":"…","right":…}}, or {@code {"$always":true}}. */
    static WorkflowCondition parse(JsonElement element) {
        if (element == null || element.isJsonNull()) {
            return always();
        }
        if (!element.isJsonObject()) {
            throw new IllegalArgumentException("a route condition is an object, not " + element);
        }
        JsonObject object = element.getAsJsonObject();
        if (object.has("$always")) {
            for (String key : object.keySet()) {
                if (!key.equals("$always")) {
                    throw new IllegalArgumentException("a $always condition carries nothing else ("
                            + object.keySet() + ")");
                }
            }
            return always();
        }
        if (!object.has("left") || !object.has("op") || !object.has("right")) {
            throw new IllegalArgumentException("a comparison needs left, op and right: " + object);
        }
        for (String key : object.keySet()) {
            if (!List.of("left", "op", "right").contains(key)) {
                throw new IllegalArgumentException("unknown key '" + key + "' in a route condition");
            }
        }
        return new Compare(WorkflowValue.parse(object.get("left")), Op.of(object.get("op").getAsString()),
                WorkflowValue.parse(object.get("right")));
    }

    /** Every node this condition reads, so the declaration check sees the whole dependency. */
    default List<WorkflowValue> values() {
        return this instanceof Compare compare ? List.of(compare.left(), compare.right()) : List.of();
    }
}