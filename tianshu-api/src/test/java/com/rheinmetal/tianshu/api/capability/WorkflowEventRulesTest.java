package com.rheinmetal.tianshu.api.capability;

import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.entity.ActorPosition;
import com.rheinmetal.tianshu.api.entity.EntityActor;
import com.rheinmetal.tianshu.api.entity.EntityActors;
import com.rheinmetal.tianshu.api.entity.EntityCapability;
import com.rheinmetal.tianshu.api.game.WorldEventSession;
import com.rheinmetal.tianshu.api.tool.CancellationSignal;
import com.rheinmetal.tianshu.api.tool.ToolAutonomy;
import com.rheinmetal.tianshu.api.tool.ToolCaller;
import com.rheinmetal.tianshu.api.tool.ToolPermission;
import com.rheinmetal.tianshu.api.tool.ToolSide;
import com.rheinmetal.tianshu.protocol.payload.WorldEventPayload;
import com.rheinmetal.tianshu.protocol.payload.WorldEventTypes;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class WorkflowEventRulesTest {
    private static final String EVENT = "maid:stamina_changed";
    private final ToolCaller caller = ToolCaller.agent("maid", false, ToolAutonomy.CONSERVATIVE);
    private final WorldEventSession server = WorldEventSession.open(ToolSide.SERVER);
    private final Action first = new Action();
    private final Action walk = new Action();
    private final AtomicInteger retreats = new AtomicInteger();

    private static class Action implements CapabilityHandler {
        final CompletableFuture<CancellationSignal> started = new CompletableFuture<>();
        final CompletableFuture<JsonObject> receipt = new CompletableFuture<>();

        public CompletableFuture<JsonObject> invoke(CapabilityContext context, JsonObject args) {
            started.complete(context.cancellation());
            return receipt;
        }
        CancellationSignal signal() throws Exception {
            return started.get(2, TimeUnit.SECONDS);
        }
    }

    @AfterEach
    void release() {
        server.close();
        for (String name : List.of("first", "walk", "retreat", "state", "wait", "handle", "normal", "captured")) {
            CapabilityCatalog.unregister(CapabilityId.of("maid", name));
        }
    }

    private void install(String name, CapabilityHandler handler) {
        var attrs = new JsonObject();
        attrs.addProperty("readOnly", name.equals("state"));
        CapabilityCatalog.register(new CapabilityDescriptor(CapabilityId.of("maid", name), CapabilityKind.of("test"),
                CapabilityBinding.LOCAL, name, ToolSide.SERVER, ToolPermission.EVERYONE, "maid", attrs), handler);
    }

    private CompletableFuture<WorkflowRun> run(WorkflowEventRule rule) {
        install("first", first);
        install("walk", walk);
        install("retreat", (ctx, args) -> {
            retreats.incrementAndGet();
            return CompletableFuture.completedFuture(success());
        });
        var declaration = new WorkflowDeclaration(CapabilityId.of("maid", "travel"), "travel",
                List.of(WorkflowInput.required("body", WorkflowInput.Type.TEXT, "NPC")),
                List.of(WorkflowStep.of("first", "maid:first").thenGoTo("walk"),
                        WorkflowStep.of("walk", "maid:walk").thenEnd(),
                        WorkflowStep.of("retreat", "maid:retreat").thenEnd()),
                Map.of(), 5, true, ActorRef.Kind.BODY, List.of(rule));
        var args = new JsonObject();
        args.addProperty("body", "npc-a");
        return WorkflowExecutor.run(declaration, args, caller, ToolSide.SERVER, CancellationSignal.NEVER);
    }

    private record CaptureStart(CompletableFuture<WorkflowRun> result, CompletableFuture<JsonObject> retreatArgs) {}

    private CaptureStart runCapturing(WorkflowEventRule rule) {
        return runCapturing(rule, "values", "stamina");
    }

    private CaptureStart runCapturing(WorkflowEventRule rule, String... staminaPath) {
        install("first", first);
        install("walk", walk);
        var retreatArgs = new CompletableFuture<JsonObject>();
        install("retreat", (ctx, args) -> {
            retreatArgs.complete(args.deepCopy());
            return CompletableFuture.completedFuture(success());
        });
        var declaration = new WorkflowDeclaration(CapabilityId.of("maid", "travel_capture"), "travel with captured events",
                List.of(WorkflowInput.required("body", WorkflowInput.Type.TEXT, "NPC")),
                List.of(WorkflowStep.of("first", "maid:first"),
                        WorkflowStep.of("walk", "maid:walk").withUpdate("incident", WorkflowValue.constant(defaultIncident())),
                        WorkflowStep.of("retreat", "maid:retreat")
                                .withArg("incident", WorkflowValue.local("incident"))
                                .withArg("stamina", WorkflowValue.localPath("incident", staminaPath))),
                Map.of("incident", WorkflowValue.local("incident")), 5, true, ActorRef.Kind.BODY, List.of(rule));
        var args = new JsonObject();
        args.addProperty("body", "npc-a");
        var result = WorkflowExecutor.run(declaration, args, caller, ToolSide.SERVER, CancellationSignal.NEVER);
        return new CaptureStart(result, retreatArgs);
    }

    private static WorkflowEventRule lowStamina() {
        return lowStaminaTo("retreat");
    }

    private static WorkflowEventRule lowStaminaTo(String destination) {
        return WorkflowEventRule.duringRun(EVENT, "body", destination,
                event -> Integer.parseInt(event.values().get("stamina")) < 20);
    }

    private static WorldEventPayload stamina(String entity, int value) {
        return new WorldEventPayload(EVENT, "owner-a", "world",
                Map.of("entityUuid", entity, "stamina", String.valueOf(value)), 1);
    }

    private static JsonObject defaultIncident() {
        return com.google.gson.JsonParser.parseString(
                "{\"source\":\"DEFAULT\",\"values\":{\"stamina\":\"100\"}}").getAsJsonObject();
    }

    private static JsonObject success() {
        var reply = new JsonObject();
        reply.addProperty("ok", true);
        return reply;
    }

    private static JsonObject success(JsonObject result) {
        var reply = success();
        reply.add("result", result);
        return reply;
    }

    private static JsonObject failure(String code) {
        var reply = new JsonObject();
        reply.addProperty("ok", false);
        reply.addProperty("code", code);
        return reply;
    }

    @Test
    void nodeScopeOnlyObservesItsVisitAndWaitsForAcknowledgement() throws Exception {
        var running = run(lowStamina().during("walk"));
        var before = first.signal();
        server.publish(stamina("npc-a", 0));
        assertFalse(before.isCancelled());
        assertFalse(server.hasSubscribers());
        first.receipt.complete(success());
        var active = walk.signal();
        try (var client = WorldEventSession.open(ToolSide.CLIENT)) {
            client.publish(stamina("npc-a", 0));
        }
        server.publish(stamina("npc-b", 0));
        server.publish(stamina("npc-a", 40));
        assertFalse(active.isCancelled());
        server.publish(stamina("npc-a", 10));
        assertTrue(active.isCancelled());
        assertEquals(0, retreats.get());
        walk.receipt.complete(failure("CANCELLED"));
        var result = running.get(2, TimeUnit.SECONDS);
        assertTrue(result.completed(), result.failure());
        assertEquals(1, retreats.get());
        assertFalse(server.hasSubscribers());
    }

    @Test
    void aCapturedScopedEventReachesTheNextNodeAndWorkflowOutput() throws Exception {
        var start = runCapturing(lowStamina().during("walk").captureAs("incident"));
        var before = first.signal();
        server.publish(stamina("npc-a", 0));
        assertFalse(before.isCancelled());
        first.receipt.complete(success());

        var active = walk.signal();
        server.publish(stamina("npc-b", 0));
        server.publish(stamina("npc-a", 40));
        assertFalse(active.isCancelled());
        server.publish(stamina("npc-a", 10));
        assertTrue(active.isCancelled());
        walk.receipt.complete(failure("CANCELLED"));

        var result = start.result().get(2, TimeUnit.SECONDS);
        var expected = eventValue(stamina("npc-a", 10));
        var retreat = start.retreatArgs().get(2, TimeUnit.SECONDS);
        assertTrue(result.completed(), result.failure());
        assertEquals("10", retreat.get("stamina").getAsString());
        assertEquals(expected, retreat.getAsJsonObject("incident"));
        assertEquals(expected, result.outputs().getAsJsonObject("incident"));
        assertFalse(server.hasSubscribers());
    }

    @Test
    void theOrdinaryPathCanSupplyTheSameWorkflowOutput() throws Exception {
        var start = runCapturing(lowStamina().captureAs("incident"));
        first.signal();
        first.receipt.complete(success());
        walk.signal();
        walk.receipt.complete(success());

        var result = start.result().get(2, TimeUnit.SECONDS);
        var expected = defaultIncident();
        assertTrue(result.completed(), result.failure());
        assertEquals(expected, start.retreatArgs().get(2, TimeUnit.SECONDS).getAsJsonObject("incident"));
        assertEquals(expected, result.outputs().getAsJsonObject("incident"));
    }

    @Test
    void runScopeAcceptsEventsInEitherNode() throws Exception {
        var running = run(lowStamina());
        first.signal();
        assertTrue(server.hasSubscribers());
        first.receipt.complete(success());
        var active = walk.signal();
        server.publish(stamina("npc-a", 1));
        assertTrue(active.isCancelled());
        walk.receipt.complete(success());
        assertTrue(running.get(2, TimeUnit.SECONDS).completed());
        assertEquals(1, retreats.get());
    }

    @Test
    void aRunScopedEventCanRedirectAfterTheActionSucceeds() throws Exception {
        var start = runCapturing(lowStamina().captureAs("incident"));
        var active = first.signal();
        var event = stamina("npc-a", 9);
        server.publish(event);
        assertTrue(active.isCancelled());
        first.receipt.complete(success());

        var result = start.result().get(2, TimeUnit.SECONDS);
        var expected = eventValue(event);
        assertTrue(result.completed(), result.failure());
        assertEquals("9", start.retreatArgs().get(2, TimeUnit.SECONDS).get("stamina").getAsString());
        assertEquals(expected, result.outputs().getAsJsonObject("incident"));
        assertFalse(walk.started.isDone());
    }

    @Test
    void serverCanNotifyTheAddressedClientAndClientPublicationsStayLocal() {
        var recipient = java.util.UUID.randomUUID();
        var event = new WorldEventPayload(EVENT, recipient.toString(), "world", Map.of("entityUuid", "npc-a"), 1);
        var local = new AtomicInteger();
        var remote = new AtomicInteger();
        try (var client = WorldEventSession.open(ToolSide.CLIENT);
             var publisher = WorldEventSession.openServer((player, message) -> {
                 assertEquals(recipient, player);
                 client.publish(message);
             })) {
            publisher.subscribe(EVENT, "npc-a", ignored -> local.incrementAndGet());
            client.subscribe(EVENT, "npc-a", ignored -> remote.incrementAndGet());
            publisher.publishToPlayer(event);
            assertEquals(1, local.get());
            assertEquals(1, remote.get());
            client.publish(event);
            assertEquals(1, local.get());
            assertEquals(2, remote.get());
            assertThrows(IllegalStateException.class, () -> client.publishToPlayer(event));
            publisher.close();
            publisher.publishToPlayer(event);
            assertEquals(2, remote.get());
        }
    }

    @Test
    void aConfirmedFailureWinsOverTheEvent() throws Exception {
        var running = run(lowStamina());
        var active = first.signal();
        server.publish(stamina("npc-a", 1));
        assertTrue(active.isCancelled());
        first.receipt.complete(failure("PATH_BLOCKED"));
        assertTrue(running.get(2, TimeUnit.SECONDS).failure().contains("PATH_BLOCKED"));
        assertEquals(0, retreats.get());
        assertFalse(server.hasSubscribers());
    }

    @Test
    void aCapturedEventDoesNotRedirectAfterTheActionFails() throws Exception {
        var start = runCapturing(lowStamina().captureAs("incident"));
        var active = first.signal();
        server.publish(stamina("npc-a", 1));
        assertTrue(active.isCancelled());
        first.receipt.complete(failure("PATH_BLOCKED"));

        var result = start.result().get(2, TimeUnit.SECONDS);
        assertFalse(result.completed());
        assertTrue(result.failure().contains("PATH_BLOCKED"), result.failure());
        assertFalse(start.retreatArgs().isDone());
        assertFalse(result.outputs().has("incident"));
        assertFalse(server.hasSubscribers());
    }

    @Test
    void unloadingOnlyTheObservedEntityStopsItsWorkflow() throws Exception {
        var running = run(lowStamina());
        var action = first.signal();
        server.entityUnloaded("npc-b");
        assertFalse(action.isCancelled());
        server.entityUnloaded("npc-a");
        assertFalse(server.hasSubscribers());
        server.publish(stamina("npc-a", 0));
        assertTrue(action.isCancelled());
        first.receipt.complete(success());
        assertTrue(running.get(2, TimeUnit.SECONDS).failure().contains("entity unloaded"));
        assertEquals(0, retreats.get());
    }

    @Test
    void leavingClientTrackingDoesNotCloseAnAuthoritativeBodyObservation() {
        var events = new AtomicInteger();
        var unloaded = new AtomicInteger();
        try (var client = WorldEventSession.open(ToolSide.CLIENT)) {
            client.subscribe(WorldEventTypes.EVENT_BODY_DAMAGE_TAKEN, "npc-a",
                    event -> events.incrementAndGet(), unloaded::incrementAndGet);
            client.entityUnloaded("npc-a");
            client.publish(bodyEvent(WorldEventTypes.EVENT_BODY_DAMAGE_TAKEN, "npc-b"));
            client.publish(bodyEvent(WorldEventTypes.EVENT_BODY_DAMAGE_TAKEN, "npc-a"));
            assertEquals(1, events.get());
            assertEquals(0, unloaded.get());
            client.publish(bodyEvent(WorldEventTypes.EVENT_BODY_UNLOADED, "npc-a"));
            assertEquals(1, unloaded.get());
            assertFalse(client.hasSubscribers());
        }
    }

    @Test
    void anExplicitTerminalRuleSurvivesRemovalOfItsSubject() throws Exception {
        record Body(String id, String ownerModule, boolean operator, ActorPosition position,
                    Set<EntityCapability> capabilities) implements EntityActor {}
        var body = new Body("npc-a", caller.id(), false, new ActorPosition("world", 0, 0, 0), Set.of());
        var unregister = EntityActors.register(id -> body.id().equals(id) ? Optional.of(body) : Optional.empty());
        try {
            var running = run(WorkflowEventRule.duringRun(WorldEventTypes.EVENT_BODY_DEATH,
                    "body", "retreat", event -> true));
            var active = first.signal();
            server.publish(bodyEvent(WorldEventTypes.EVENT_BODY_DEATH, "npc-b"));
            assertFalse(active.isCancelled());
            server.publish(bodyEvent(WorldEventTypes.EVENT_BODY_DEATH, "npc-a"));
            server.publish(bodyEvent(WorldEventTypes.EVENT_BODY_UNLOADED, "npc-a"));
            assertTrue(active.isCancelled());
            assertFalse(server.hasSubscribers());
            first.receipt.complete(success());
            var result = running.get(2, TimeUnit.SECONDS);
            assertTrue(result.completed(), result.failure());
            assertEquals(1, retreats.get());
        } finally {
            unregister.run();
        }
    }

    private static WorldEventPayload bodyEvent(String type, String id) {
        return new WorldEventPayload(type, "owner", "world", Map.of(WorldEventTypes.VALUE_ENTITY_UUID, id), 1);
    }

    @Test
    void endingTheSessionDiscardsLateNotificationsAndReceipts() throws Exception {
        var running = run(lowStamina());
        var active = first.signal();
        server.close();
        server.publish(stamina("npc-a", 0));
        assertTrue(active.isCancelled());
        first.receipt.complete(success());
        assertTrue(running.get(2, TimeUnit.SECONDS).failure().contains("session ended"));
        assertFalse(walk.started.isDone());
        assertEquals(0, retreats.get());
    }

    @Test
    void entrySnapshotCanRedirectBeforeTheFirstAction() throws Exception {
        verifySnapshot(true);
    }

    @Test
    void anEventDuringTheSnapshotIsRetained() throws Exception {
        verifySnapshot(false);
    }

    @Test
    void anInitialQueryCaptureIsAvailableBeforeTheFirstAction() throws Exception {
        var snapshot = new CompletableFuture<JsonObject>();
        var observedBody = new CompletableFuture<String>();
        install("state", (ctx, args) -> {
            observedBody.complete(args.get("body").getAsString());
            return snapshot;
        });
        var rule = lowStamina().captureAs("incident").initially(NodeWatch.of("maid:state"));
        var start = runCapturing(rule, "result", "stamina");
        assertEquals("npc-a", observedBody.get(2, TimeUnit.SECONDS));

        var queryResult = com.google.gson.JsonParser.parseString("{\"fired\":true,\"stamina\":8}").getAsJsonObject();
        snapshot.complete(success(queryResult));

        var result = start.result().get(2, TimeUnit.SECONDS);
        var expected = new JsonObject();
        expected.addProperty("source", "INITIAL_QUERY");
        expected.add("result", queryResult);
        assertTrue(result.completed(), result.failure());
        assertEquals("8", start.retreatArgs().get(2, TimeUnit.SECONDS).get("stamina").getAsString());
        assertEquals(expected, start.retreatArgs().get(2, TimeUnit.SECONDS).getAsJsonObject("incident"));
        assertEquals(expected, result.outputs().getAsJsonObject("incident"));
        assertFalse(first.started.isDone());
    }

    @Test
    void theFirstMatchingEventWinsWhileTheInitialQueryIsPending() throws Exception {
        var snapshot = new CompletableFuture<JsonObject>();
        install("state", (ctx, args) -> snapshot);
        var start = runCapturing(lowStamina().captureAs("incident").initially(NodeWatch.of("maid:state")));
        var event = stamina("npc-a", 7);
        server.publish(event);
        var queryResult = com.google.gson.JsonParser.parseString("{\"fired\":true,\"stamina\":5}").getAsJsonObject();
        snapshot.complete(success(queryResult));

        var result = start.result().get(2, TimeUnit.SECONDS);
        var expected = eventValue(event);
        assertTrue(result.completed(), result.failure());
        assertEquals(expected, start.retreatArgs().get(2, TimeUnit.SECONDS).getAsJsonObject("incident"));
        assertEquals(expected, result.outputs().getAsJsonObject("incident"));
        assertFalse(first.started.isDone());
    }

    @Test
    void aLoopCanCaptureANewEventOnEachVisit() throws Exception {
        var waiting = new RepeatableAction();
        var handled = new LinkedBlockingQueue<JsonObject>();
        var handledCount = new AtomicInteger();
        install("wait", waiting);
        install("handle", (ctx, args) -> {
            handled.add(args.deepCopy());
            var result = new JsonObject();
            result.addProperty("round", handledCount.incrementAndGet());
            result.addProperty("stamina", args.get("stamina").getAsString());
            return CompletableFuture.completedFuture(success(result));
        });
        install("normal", (ctx, args) -> CompletableFuture.completedFuture(success()));
        install("captured", (ctx, args) -> CompletableFuture.completedFuture(success()));

        var declaration = new WorkflowDeclaration(CapabilityId.of("maid", "event_loop"), "repeat event capture",
                List.of(WorkflowInput.required("body", WorkflowInput.Type.TEXT, "NPC")),
                List.of(WorkflowStep.of("wait", "maid:wait").thenGoTo("normal"),
                        WorkflowStep.of("handle", "maid:handle")
                                .withArg("incident", WorkflowValue.local("incident"))
                                .withArg("stamina", WorkflowValue.localPath("incident", "values", "stamina"))
                                .withUpdate("round", WorkflowValue.nodeField("handle", "round"))
                                .withRoute("wait", WorkflowCondition.compare(WorkflowValue.local("round"),
                                        WorkflowCondition.Op.LT, WorkflowValue.constant(2)))
                                .thenGoTo("captured"),
                        WorkflowStep.of("normal", "maid:normal")
                                .withUpdate("incident", WorkflowValue.constant(defaultIncident()))
                                .thenEnd(),
                        WorkflowStep.of("captured", "maid:captured").thenEnd()),
                Map.of("incident", WorkflowValue.local("incident")), 20, true, ActorRef.Kind.BODY,
                List.of(lowStaminaTo("handle").captureAs("incident")));
        var args = new JsonObject();
        args.addProperty("body", "npc-a");
        var running = WorkflowExecutor.run(declaration, args, caller, ToolSide.SERVER, CancellationSignal.NEVER);

        for (int expectedStamina : List.of(6, 3)) {
            var cycle = waiting.next();
            var event = stamina("npc-a", expectedStamina);
            server.publish(event);
            assertTrue(cycle.cancellation().isCancelled());
            cycle.receipt().complete(failure("CANCELLED"));
            var received = handled.poll(2, TimeUnit.SECONDS);
            assertNotNull(received);
            assertEquals(String.valueOf(expectedStamina), received.get("stamina").getAsString());
            assertEquals(eventValue(event), received.getAsJsonObject("incident"));
        }

        var result = running.get(2, TimeUnit.SECONDS);
        assertTrue(result.completed(), result.failure());
        assertEquals(eventValue(stamina("npc-a", 3)), result.outputs().getAsJsonObject("incident"));
        assertEquals(2, handledCount.get());
        assertFalse(server.hasSubscribers());
    }

    private void verifySnapshot(boolean alreadyLow) throws Exception {
        var snapshot = new CompletableFuture<JsonObject>();
        var observedBody = new CompletableFuture<String>();
        install("state", (ctx, args) -> {
            observedBody.complete(args.get("body").getAsString());
            return snapshot;
        });
        var running = run(lowStamina().initially(NodeWatch.of("maid:state")));
        assertEquals("npc-a", observedBody.get(2, TimeUnit.SECONDS));
        if (!alreadyLow) server.publish(stamina("npc-a", 1));
        var reply = success();
        reply.addProperty("fired", alreadyLow);
        snapshot.complete(reply);
        assertTrue(running.get(2, TimeUnit.SECONDS).completed());
        assertFalse(first.started.isDone());
        assertEquals(1, retreats.get());
        assertFalse(server.hasSubscribers());
    }

    private static JsonObject eventValue(WorldEventPayload event) {
        var value = new JsonObject();
        value.addProperty("source", "EVENT");
        value.addProperty("eventType", event.eventType());
        value.addProperty("playerId", event.playerId());
        value.addProperty("dimensionId", event.dimensionId());
        var fields = new JsonObject();
        event.values().forEach(fields::addProperty);
        value.add("values", fields);
        value.addProperty("occurredAtMillis", event.occurredAtMillis());
        return value;
    }

    private static final class RepeatableAction implements CapabilityHandler {
        private final BlockingQueue<Cycle> cycles = new LinkedBlockingQueue<>();

        @Override
        public CompletableFuture<JsonObject> invoke(CapabilityContext context, JsonObject args) {
            var receipt = new CompletableFuture<JsonObject>();
            cycles.add(new Cycle(context.cancellation(), receipt));
            return receipt;
        }

        Cycle next() throws Exception {
            var cycle = cycles.poll(2, TimeUnit.SECONDS);
            assertNotNull(cycle, "workflow did not enter its next wait node");
            return cycle;
        }
    }

    private record Cycle(CancellationSignal cancellation, CompletableFuture<JsonObject> receipt) {}
}
