package com.rheinmetal.tianshu.api.capability;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The data one workflow run owns: its inputs, what each node answered, and its local state.
 *
 * <p>It is created per call and dropped at the end, so two concurrent runs of the same plan cannot see each other's
 * values — the isolation the model needs when it fires two workflows in one turn. Node results are keyed by node name
 * and only ever grow, which is what makes "did this run already produce that field" answerable.</p>
 */
final class WorkflowRunState {

    private final Map<String, JsonElement> inputs = new LinkedHashMap<>();
    private final Map<String, JsonObject> nodeResults = new LinkedHashMap<>();
    private final Map<String, JsonElement> locals = new LinkedHashMap<>();

    void putInput(String name, JsonElement value) {
        if (value != null) {
            inputs.put(name, value);
        }
    }

    /** Records what a node answered, in the shape later nodes read fields from. */
    void putNodeResult(String node, JsonObject result) {
        nodeResults.put(node, result);
    }

    void putLocal(String name, JsonElement value) {
        locals.put(name, value);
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

    boolean hasNodeResult(String node) {
        return nodeResults.containsKey(node);
    }
}