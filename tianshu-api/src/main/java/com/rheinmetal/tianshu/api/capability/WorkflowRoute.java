package com.rheinmetal.tianshu.api.capability;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.Objects;

/**
 * Where a node goes next.
 *
 * <p>{@code to} names a node — a later one, an earlier one, or the node itself, which is how a plan loops — and an empty
 * {@code to} ends the run. The route carries its condition, so the order of the list is the priority: the first route
 * whose condition holds is taken, and that is the answer to "two conditions are true at once".</p>
 *
 * <p>A node with no routes at all is a linear step: it goes to the next node, and the last one ends the run. That is why
 * a declaration written before routes existed needs no rewrite — it already means "one successor, in order".</p>
 */
public record WorkflowRoute(String to, WorkflowCondition when) {

    public WorkflowRoute {
        to = to == null ? "" : to.trim();
        when = when == null ? WorkflowCondition.always() : when;
    }

    /** The fallback: taken when nothing before it matched. */
    public static WorkflowRoute always(String to) {
        return new WorkflowRoute(to, WorkflowCondition.always());
    }

    /** Ends the run. */
    public static WorkflowRoute end() {
        return new WorkflowRoute("", WorkflowCondition.always());
    }

    /** A conditional jump to a named node. */
    public static WorkflowRoute when(String to, WorkflowCondition condition) {
        return new WorkflowRoute(to, condition);
    }

    public boolean ends() {
        return to.isEmpty();
    }

    /** True when this route is the fallback of its node, which every node with routes needs. */
    public boolean unconditional() {
        return when instanceof WorkflowCondition.Always;
    }

    /** The route written as {@code {"to":"scan","when":{…}}}; {@code "end"} is accepted as the readable spelling. */
    static WorkflowRoute parse(JsonElement element) {
        if (element == null || !element.isJsonObject()) {
            throw new IllegalArgumentException("a route is an object with to and when, not " + element);
        }
        JsonObject object = element.getAsJsonObject();
        for (String key : object.keySet()) {
            if (!key.equals("to") && !key.equals("when")) {
                throw new IllegalArgumentException("unknown key '" + key + "' in a route");
            }
        }
        JsonElement to = object.get("to");
        String name = to == null || to.isJsonNull() ? "" : to.getAsString().trim();
        if (name.equals("end")) {
            name = "";
        }
        return new WorkflowRoute(name, WorkflowCondition.parse(object.get("when")));
    }

    @Override
    public String toString() {
        return (ends() ? "end" : to) + (unconditional() ? "" : " when " + when);
    }

    /** The node this route reads, or null. Routed conditions can look at results, so the check includes them. */
    public java.util.List<WorkflowValue> values() {
        return java.util.List.copyOf(when.values());
    }
}