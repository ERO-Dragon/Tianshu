package com.rheinmetal.tianshu.api.capability;

import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.api.entity.EntityActors;
import com.rheinmetal.tianshu.api.game.WorldEventSession;
import com.rheinmetal.tianshu.api.tool.CancellationSignal;
import com.rheinmetal.tianshu.api.tool.RunBudget;
import com.rheinmetal.tianshu.api.tool.ToolCaller;
import com.rheinmetal.tianshu.api.tool.ToolSide;
import com.rheinmetal.tianshu.protocol.payload.WorldEventPayload;
import com.rheinmetal.tianshu.protocol.payload.WorldEventTypes;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Each scope owns subscriptions from one visit. Notifications latch a transition; only the executor moves the cursor. */
final class WorkflowEventObservation implements AutoCloseable {
    private record WatchKey(String eventType, String entity) {}

    private static final class WatchGroup {
        private final String eventType;
        private final String entity;
        private final List<WorkflowEventStream> streams = new ArrayList<>();
        private final List<WorkflowEventRule> rules = new ArrayList<>();

        private WatchGroup(String eventType, String entity) {
            this.eventType = eventType;
            this.entity = entity;
        }
    }

    record Transition(String destination, String captureLocal, JsonObject capture) {
        Transition {
            if ((captureLocal == null) != (capture == null)) {
                throw new IllegalArgumentException("an event transition needs both a capture local and its value");
            }
        }
    }

    private final WorldEventSession session;
    private final WorkflowRunState state;
    private final List<Runnable> releases = new ArrayList<>();
    private boolean closed;
    private Transition transition;
    private String terminalSubject;
    private String failure;

    WorkflowEventObservation(WorldEventSession session, WorkflowRunState state) {
        this.session = session;
        this.state = state;
    }

    CompletableFuture<Void> open(List<WorkflowEventRule> rules, List<WorkflowEventStream> streams, ToolCaller caller,
                                 ToolSide side, RunBudget budget, CancellationSignal stop) {
        List<CompletableFuture<?>> snapshots = new ArrayList<>();
        try {
            Map<WatchKey, WatchGroup> groups = new LinkedHashMap<>();
            for (var stream : streams) {
                var input = state.input(stream.entityInput());
                if (session == null || session.closed()) throw new IllegalStateException("world event session unavailable");
                if (input == null || !input.isJsonPrimitive() || !input.getAsJsonPrimitive().isString()
                        || input.getAsString().isBlank()) throw new IllegalArgumentException("missing entity input " + stream.entityInput());
                String entity = entity(stream.eventType(), input.getAsString(), caller, side);
                group(groups, stream.eventType(), entity).streams.add(stream);
            }
            for (var rule : rules) {
                var input = state.input(rule.entityInput());
                if (session == null || session.closed()) throw new IllegalStateException("world event session unavailable");
                if (input == null || !input.isJsonPrimitive() || !input.getAsJsonPrimitive().isString()
                        || input.getAsString().isBlank()) throw new IllegalArgumentException("missing entity input " + rule.entityInput());
                String entity = entity(rule.eventType(), input.getAsString(), caller, side);
                group(groups, rule.eventType(), entity).rules.add(rule);
            }
            for (WatchGroup group : groups.values()) {
                Runnable onUnload = group.rules.isEmpty() ? () -> {} : () -> unloaded(group.entity);
                releases.add(session.subscribe(group.eventType, group.entity,
                        event -> receive(group, event), onUnload));
            }
            for (var stream : streams) {
                state.markEventStreamObserved(stream.local());
            }
            for (var rule : rules) {
                var query = rule.initialQuery();
                if (query == null || triggered() || stop.isCancelled() || budget.expired()) continue;
                var probe = CapabilityCatalog.readProbe(query.probe(), caller, side, budget);
                var args = query.probeArgs();
                args.add(rule.entityInput(), state.input(rule.entityInput()));
                var context = new CapabilityContext(caller, side, () -> stop.isCancelled() || ended() || budget.expired());
                snapshots.add(probe.invoke(context, args).copy().orTimeout(budget.remainingNanos(), TimeUnit.NANOSECONDS)
                        .handle((reply, error) -> {
                            synchronized (this) {
                                String reason = WorkflowExecutor.refusalOf(reply, error);
                                if (reason != null) failure = reason;
                                else if (!closed && transition == null && NodeWatch.firedIn(reply)) {
                                    JsonObject capture = rule.captureLocal() == null ? null : initialCapture(reply);
                                    transition = new Transition(rule.destination(), rule.captureLocal(), capture);
                                }
                            }
                            return null;
                        }));
            }
        } catch (RuntimeException unavailable) {
            synchronized (this) { failure = unavailable.toString(); }
        }
        return CompletableFuture.allOf(snapshots.toArray(CompletableFuture[]::new));
    }

    private static WatchGroup group(Map<WatchKey, WatchGroup> groups, String eventType, String entity) {
        return groups.computeIfAbsent(new WatchKey(eventType, entity), ignored -> new WatchGroup(eventType, entity));
    }

    private static String entity(String eventType, String entity, ToolCaller caller, ToolSide side) {
        return side == ToolSide.SERVER && WorldEventTypes.isBodyEvent(eventType)
                ? EntityActors.reference(caller, entity).id() : entity;
    }

    private synchronized void unloaded(String entity) {
        if (!closed && !entity.equals(terminalSubject)) failure = "observed entity unloaded: " + entity;
    }

    private synchronized void receive(WatchGroup group, WorldEventPayload event) {
        if (closed || failure != null || session.closed()) return;
        for (var stream : group.streams) {
            try {
                if (stream.condition().test(event)) {
                    state.appendEvent(stream.local(), stream.capacity(), () -> estimatedCaptureBytes(event),
                            () -> eventCapture(event));
                }
            } catch (RuntimeException invalid) {
                failure = "event stream " + stream.eventType() + ": " + invalid;
                return;
            }
        }
        for (var rule : group.rules) {
            if (transition != null) return;
            try {
                if (rule.condition().test(event)) {
                    JsonObject capture = rule.captureLocal() == null ? null : eventCapture(event);
                    transition = new Transition(rule.destination(), rule.captureLocal(), capture);
                    if (WorldEventTypes.EVENT_BODY_UNLOADED.equals(rule.eventType())
                            || WorldEventTypes.EVENT_BODY_DEATH.equals(rule.eventType())) {
                        terminalSubject = event.values().get(WorldEventTypes.VALUE_ENTITY_UUID);
                    }
                    return;
                }
            } catch (RuntimeException invalid) {
                failure = "event " + rule.eventType() + ": " + invalid;
                return;
            }
        }
    }

    private static long estimatedCaptureBytes(WorldEventPayload event) {
        long size = 256L + estimatedJsonText(event.eventType())
                + estimatedJsonText(event.playerId()) + estimatedJsonText(event.dimensionId());
        for (var entry : event.values().entrySet()) {
            size += estimatedJsonText(entry.getKey()) + estimatedJsonText(entry.getValue()) + 3L;
            if (size > WorkflowEventStream.MAX_RETAINED_BYTES) return size;
        }
        return size;
    }

    /** Upper bound for a JSON-escaped UTF-16 string, including its surrounding quotes. */
    private static long estimatedJsonText(String value) {
        return 2L + (long) value.length() * 6L;
    }

    private static JsonObject initialCapture(JsonObject reply) {
        JsonObject result = reply.has("result") && reply.get("result").isJsonObject()
                ? reply.getAsJsonObject("result").deepCopy() : reply.deepCopy();
        JsonObject capture = new JsonObject();
        capture.addProperty("source", "INITIAL_QUERY");
        capture.add("result", result);
        return capture;
    }

    private static JsonObject eventCapture(WorldEventPayload event) {
        JsonObject capture = new JsonObject();
        capture.addProperty("source", "EVENT");
        capture.addProperty("eventType", event.eventType());
        capture.addProperty("playerId", event.playerId());
        capture.addProperty("dimensionId", event.dimensionId());
        JsonObject values = new JsonObject();
        event.values().forEach(values::addProperty);
        capture.add("values", values);
        capture.addProperty("occurredAtMillis", event.occurredAtMillis());
        return capture;
    }

    synchronized String failure() {
        return session != null && session.closed() ? "world event session ended" : failure;
    }

    private synchronized boolean ended() {
        return closed || failure() != null;
    }

    synchronized boolean triggered() {
        return transition != null || failure() != null;
    }

    /** Consume one latched transition. A run-wide subscription remains active across the jump. */
    synchronized Transition take() {
        Transition next = transition;
        transition = null;
        return next;
    }

    @Override
    public synchronized void close() {
        closed = true;
        releases.forEach(Runnable::run);
        releases.clear();
    }
}
