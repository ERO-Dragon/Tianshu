package com.rheinmetal.tianshu.api.capability;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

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
    private final Map<String, Long> eventStreamBytes = new LinkedHashMap<>();

    WorkflowRunState(JsonObject inputs, List<WorkflowEventStream> eventStreams) {
        this.inputs = inputs;
        for (WorkflowEventStream stream : eventStreams) {
            initializeEventStream(stream.local());
        }
    }

    /** Records what a node answered, in the shape later nodes read fields from. */
    void putNodeResult(String node, JsonObject result) {
        nodeResults.put(node, result);
    }

    synchronized void putLocal(String name, JsonElement value) {
        locals.put(name, value.deepCopy());
    }

    JsonElement input(String name) {
        return inputs.get(name);
    }

    JsonObject nodeResult(String node) {
        return nodeResults.get(node);
    }

    synchronized JsonElement local(String name) {
        JsonElement value = locals.get(name);
        return value == null ? null : value.deepCopy();
    }

    synchronized void discardResultsFrom(int first, Map<String, Integer> indices) {
        nodeResults.keySet().removeIf(name -> indices.get(name) >= first);
    }

    /** Records every match while retaining only a bounded prefix of the stream. */
    synchronized void appendEvent(String local, int capacity, LongSupplier estimatedBytes,
                                  Supplier<JsonObject> capture) {
        JsonElement value = locals.get(local);
        if (value == null || !value.isJsonObject()) {
            throw new IllegalStateException("event stream local '" + local + "' is not an event stream");
        }
        JsonObject stream = value.getAsJsonObject();
        JsonElement eventsValue = stream.get("events");
        if (eventsValue == null || !eventsValue.isJsonArray()) {
            throw new IllegalStateException("event stream local '" + local + "' has no events list");
        }
        JsonArray events = eventsValue.getAsJsonArray();
        long count = stream.has("count") && stream.get("count").isJsonPrimitive()
                ? stream.get("count").getAsLong() : 0L;
        stream.addProperty("count", count + 1L);
        if (stream.get("truncated").getAsBoolean()) {
            return;
        }
        if (events.size() >= capacity) {
            stream.addProperty("truncated", true);
            return;
        }
        long size = estimatedBytes.getAsLong();
        long retained = eventStreamBytes.getOrDefault(local, 0L);
        if (size < 0L || size > WorkflowEventStream.MAX_RETAINED_BYTES - retained) {
            stream.addProperty("truncated", true);
            return;
        }
        events.add(capture.get());
        eventStreamBytes.put(local, retained + size);
    }

    synchronized void markEventStreamObserved(String local) {
        JsonElement value = locals.get(local);
        if (value == null || !value.isJsonObject()) {
            throw new IllegalStateException("event stream local '" + local + "' is not an event stream");
        }
        value.getAsJsonObject().addProperty("observed", true);
    }

    private void initializeEventStream(String local) {
        if (locals.containsKey(local)) {
            throw new IllegalArgumentException("event stream local '" + local + "' is declared twice");
        }
        JsonObject stream = new JsonObject();
        stream.add("events", new JsonArray());
        stream.addProperty("count", 0L);
        stream.addProperty("truncated", false);
        stream.addProperty("observed", false);
        locals.put(local, stream);
        eventStreamBytes.put(local, 0L);
    }
}
