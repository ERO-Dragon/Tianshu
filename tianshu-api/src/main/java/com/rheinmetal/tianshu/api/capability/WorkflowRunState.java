package com.rheinmetal.tianshu.api.capability;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The data one workflow run owns: its inputs, what each node answered, and its local state.
 *
 * <p>It is created per call and dropped at the end, so two concurrent runs of the same plan cannot see each other's
 * values — the isolation the model needs when it fires two workflows in one turn. Back edges invalidate the revisited nodes. Explicit locals survive across iterations.</p>
 */
final class WorkflowRunState {

    private final JsonObject inputs;
    private final Map<String, JsonObject> nodeResults = new LinkedHashMap<>();
    private final Map<String, JsonElement> locals = new LinkedHashMap<>();

    WorkflowRunState(JsonObject inputs) {
        this.inputs = inputs;
    }

    /** Records what a node answered, in the shape later nodes read fields from. */
    void putNodeResult(String node, JsonObject result) {
        nodeResults.put(node, result);
    }

    void putLocal(String name, JsonElement value) {
        locals.put(name, value.deepCopy());
    }

    JsonElement input(String name) {
        return inputs.get(name);
    }

    JsonObject nodeResult(String node) {
        return nodeResults.get(node);
    }

    JsonElement local(String name) {
        return locals.get(name);
    }

    void discardResultsFrom(int first, Map<String, Integer> indices) {
        nodeResults.keySet().removeIf(name -> indices.get(name) >= first);
    }
}
