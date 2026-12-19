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
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Each scope owns subscriptions from one visit. Notifications latch a transition; only the executor moves the cursor. */
final class WorkflowEventObservation implements AutoCloseable {
    record Transition(String destination, String captureLocal, JsonObject capture) {
        Transition {
            if ((captureLocal == null) != (capture == null)) {
                throw new IllegalArgumentException("an event transition needs both a capture local and its value");
            }
        }
    }

    private final WorldEventSession session;
    private final List<Runnable> releases = new ArrayList<>();
    private boolean closed;
    private Transition transition;
    private String terminalSubject;
    private String failure;

    WorkflowEventObservation(WorldEventSession session) {
        this.session = session;
    }

    CompletableFuture<Void> open(List<WorkflowEventRule> rules, WorkflowRunState state, ToolCaller caller,
                                 ToolSide side, RunBudget budget, CancellationSignal stop) {
        List<CompletableFuture<?>> snapshots = new ArrayList<>();
        try {
            for (var rule : rules) {
                var input = state.input(rule.entityInput());
                if (session == null || session.closed()) throw new IllegalStateException("world event session unavailable");
                if (input == null || !input.isJsonPrimitive() || !input.getAsJsonPrimitive().isString()
                        || input.getAsString().isBlank()) throw new IllegalArgumentException("missing entity input " + rule.entityInput());
                String entity = side == ToolSide.SERVER && WorldEventTypes.isBodyEvent(rule.eventType())
                        ? EntityActors.reference(caller, input.getAsString()).id() : input.getAsString();
                releases.add(session.subscribe(rule.eventType(), entity, event -> receive(rule, event),
                        () -> unloaded(entity)));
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

    private synchronized void unloaded(String entity) {
        if (!closed && !entity.equals(terminalSubject)) failure = "observed entity unloaded: " + entity;
    }

    private synchronized void receive(WorkflowEventRule rule, WorldEventPayload event) {
        if (closed || transition != null || failure != null || session.closed()) return;
        try {
            if (rule.condition().test(event)) {
                JsonObject capture = rule.captureLocal() == null ? null : eventCapture(event);
                transition = new Transition(rule.destination(), rule.captureLocal(), capture);
                if (WorldEventTypes.EVENT_BODY_UNLOADED.equals(rule.eventType())
                        || WorldEventTypes.EVENT_BODY_DEATH.equals(rule.eventType())) {
                    terminalSubject = event.values().get(WorldEventTypes.VALUE_ENTITY_UUID);
                }
            }
        } catch (RuntimeException invalid) {
            failure = "event " + rule.eventType() + ": " + invalid;
        }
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
