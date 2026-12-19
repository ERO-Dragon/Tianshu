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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkflowEventStreamTest {
    private static final String EVENT = "maid:stamina_changed";
    private static final ToolCaller CALLER = ToolCaller.agent("maid", false, ToolAutonomy.CONSERVATIVE);
    private final WorldEventSession server = WorldEventSession.open(ToolSide.SERVER);
    private final CompletableFuture<CancellationSignal> started = new CompletableFuture<>();
    private final CompletableFuture<JsonObject> receipt = new CompletableFuture<>();

    @AfterEach
    void cleanUp() {
        server.close();
        CapabilityCatalog.unregister(CapabilityId.of("maid", "wait"));
        CapabilityCatalog.unregister(CapabilityId.of("maid", "retreat"));
    }

    @Test
    void recordsAllMatchingEventsInArrivalOrder() throws Exception {
        installWait();
        var declaration = declaration(List.of(WorkflowEventStream.duringRun(EVENT, "body", "history",
                ignored -> true)), Map.of("history", WorkflowValue.local("history")));
        var args = bodyArgs();
        var running = WorkflowExecutor.run(declaration, args, CALLER, ToolSide.SERVER, CancellationSignal.NEVER);
        started.get(2, TimeUnit.SECONDS);

        publish(9);
        publish(7);
        publish(5);
        receipt.complete(success());

        var result = running.get(2, TimeUnit.SECONDS);
        assertTrue(result.completed(), result.failure());
        var history = result.outputs().getAsJsonObject("history");
        assertEquals(3, history.get("count").getAsInt());
        assertFalse(history.get("truncated").getAsBoolean());
        assertTrue(history.get("observed").getAsBoolean());
        assertEquals("9", history.getAsJsonArray("events").get(0).getAsJsonObject()
                .getAsJsonObject("values").get("stamina").getAsString());
        assertEquals("7", history.getAsJsonArray("events").get(1).getAsJsonObject()
                .getAsJsonObject("values").get("stamina").getAsString());
        assertEquals("5", history.getAsJsonArray("events").get(2).getAsJsonObject()
                .getAsJsonObject("values").get("stamina").getAsString());
        assertFalse(server.hasSubscribers());
    }

    @Test
    void keepsTheFirstEntriesAndMarksAStreamThatExceededItsCapacity() throws Exception {
        installWait();
        var stream = WorkflowEventStream.duringRun(EVENT, "body", "history", ignored -> true).withCapacity(2);
        var declaration = declaration(List.of(stream), Map.of("history", WorkflowValue.local("history")));
        var running = WorkflowExecutor.run(declaration, bodyArgs(), CALLER, ToolSide.SERVER, CancellationSignal.NEVER);
        started.get(2, TimeUnit.SECONDS);

        publish(9);
        publish(7);
        publish(5);
        receipt.complete(success());

        var history = running.get(2, TimeUnit.SECONDS).outputs().getAsJsonObject("history");
        assertEquals(3, history.get("count").getAsInt());
        assertTrue(history.get("truncated").getAsBoolean());
        assertEquals(2, history.getAsJsonArray("events").size());
        assertEquals("9", history.getAsJsonArray("events").get(0).getAsJsonObject()
                .getAsJsonObject("values").get("stamina").getAsString());
        assertEquals("7", history.getAsJsonArray("events").get(1).getAsJsonObject()
                .getAsJsonObject("values").get("stamina").getAsString());
    }

    @Test
    void boundsRetainedPayloadSizeAsWellAsEntryCount() throws Exception {
        installWait();
        var declaration = declaration(List.of(WorkflowEventStream.duringRun(EVENT, "body", "history",
                ignored -> true)), Map.of("history", WorkflowValue.local("history")));
        var running = WorkflowExecutor.run(declaration, bodyArgs(), CALLER, ToolSide.SERVER, CancellationSignal.NEVER);
        started.get(2, TimeUnit.SECONDS);

        server.publish(new WorldEventPayload(EVENT, "owner-a", "world",
                Map.of("entityUuid", "npc-a", "text", "x".repeat(WorkflowEventStream.MAX_RETAINED_BYTES)), 1));
        publish(5);
        receipt.complete(success());

        var history = running.get(2, TimeUnit.SECONDS).outputs().getAsJsonObject("history");
        assertEquals(2, history.get("count").getAsInt());
        assertTrue(history.get("truncated").getAsBoolean());
        assertEquals(0, history.getAsJsonArray("events").size());
    }

    @Test
    void terminalOutputWaitsForItsCurrentEventCallback() throws Exception {
        var callbackStarted = new CountDownLatch(1);
        var releaseCallback = new CountDownLatch(1);
        var stream = WorkflowEventStream.duringRun(EVENT, "body", "history", ignored -> {
            callbackStarted.countDown();
            try {
                if (!releaseCallback.await(2, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("test callback was not released");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(interrupted);
            }
            return true;
        });
        installWait();
        var declaration = declaration(List.of(stream), Map.of("history", WorkflowValue.local("history")));
        var running = WorkflowExecutor.run(declaration, bodyArgs(), CALLER, ToolSide.SERVER, CancellationSignal.NEVER);
        started.get(2, TimeUnit.SECONDS);
        var publisher = new Thread(() -> publish(1));
        publisher.start();
        assertTrue(callbackStarted.await(2, TimeUnit.SECONDS));
        var completer = new Thread(() -> receipt.complete(success()));
        completer.start();
        try {
            awaitBlocked(completer);
            assertFalse(running.isDone(), "terminal output must wait until the active event is recorded");
        } finally {
            releaseCallback.countDown();
        }
        completer.join(2_000L);
        publisher.join(2_000L);
        assertFalse(completer.isAlive());
        assertFalse(publisher.isAlive());
        var history = running.get(2, TimeUnit.SECONDS).outputs().getAsJsonObject("history");
        assertEquals(1, history.get("count").getAsInt());
        assertEquals(1, history.getAsJsonArray("events").size());
    }

    private static void awaitBlocked(Thread thread) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (thread.getState() != Thread.State.BLOCKED && System.nanoTime() < deadline) {
            Thread.sleep(1L);
        }
        assertEquals(Thread.State.BLOCKED, thread.getState());
    }

    @Test
    void recordsEventsAfterTheFirstEventHasLatchedAWorkflowTransition() throws Exception {
        installWait();
        var retreatArgs = new CompletableFuture<JsonObject>();
        install("retreat", (context, args) -> {
            retreatArgs.complete(args.deepCopy());
            return CompletableFuture.completedFuture(success());
        });
        var rule = WorkflowEventRule.duringRun(EVENT, "body", "retreat", ignored -> true);
        var stream = WorkflowEventStream.duringRun(EVENT, "body", "history", ignored -> true);
        var declaration = new WorkflowDeclaration(CapabilityId.of("maid", "stream_transition"), "stream and transition",
                List.of(WorkflowInput.required("body", WorkflowInput.Type.TEXT, "NPC")),
                List.of(WorkflowStep.of("wait", "maid:wait"),
                        WorkflowStep.of("retreat", "maid:retreat")
                                .withArg("history", WorkflowValue.local("history"))),
                Map.of("history", WorkflowValue.local("history")), 5, true, ActorRef.Kind.BODY,
                List.of(rule), List.of(stream));
        var running = WorkflowExecutor.run(declaration, bodyArgs(), CALLER, ToolSide.SERVER, CancellationSignal.NEVER);
        started.get(2, TimeUnit.SECONDS);

        publish(9);
        publish(7);
        receipt.complete(success());

        var result = running.get(2, TimeUnit.SECONDS);
        assertTrue(result.completed(), result.failure());
        var history = result.outputs().getAsJsonObject("history");
        assertEquals(2, history.get("count").getAsInt());
        assertEquals(2, history.getAsJsonArray("events").size());
        assertEquals(2, retreatArgs.get(2, TimeUnit.SECONDS).getAsJsonObject("history")
                .get("count").getAsInt());
    }

    @Test
    void exposesAnEmptyStreamWhenNoEventArrived() {
        install("wait", (context, args) -> CompletableFuture.completedFuture(success()));
        var declaration = declaration(List.of(WorkflowEventStream.duringRun(EVENT, "body", "history",
                ignored -> true)), Map.of("history", WorkflowValue.local("history")));
        var result = WorkflowExecutor.run(declaration, bodyArgs(), CALLER, ToolSide.SERVER, CancellationSignal.NEVER).join();
        assertTrue(result.completed(), result.failure());
        var history = result.outputs().getAsJsonObject("history");
        assertEquals(0, history.get("count").getAsInt());
        assertFalse(history.get("truncated").getAsBoolean());
        assertTrue(history.get("observed").getAsBoolean());
        assertEquals(0, history.getAsJsonArray("events").size());
    }

    @Test
    void leavesANodeScopedStreamUnobservedWhenItsNodeIsNotReached() {
        install("retreat", (context, args) -> CompletableFuture.completedFuture(success()));
        var stream = WorkflowEventStream.duringRun(EVENT, "body", "history", ignored -> true).during("wait");
        var declaration = new WorkflowDeclaration(CapabilityId.of("maid", "unreached_stream"), "unreached stream",
                List.of(WorkflowInput.required("body", WorkflowInput.Type.TEXT, "NPC")),
                List.of(WorkflowStep.of("wait", "maid:wait").guardedBy(WorkflowCondition.compare(
                                WorkflowValue.constant(0), WorkflowCondition.Op.GT, WorkflowValue.constant(0)), "finish"),
                        WorkflowStep.of("finish", "maid:retreat")),
                Map.of("history", WorkflowValue.local("history")), 5, true, ActorRef.Kind.BODY, List.of(), List.of(stream));

        var result = WorkflowExecutor.run(declaration, bodyArgs(), CALLER, ToolSide.SERVER, CancellationSignal.NEVER).join();

        assertTrue(result.completed(), result.failure());
        var history = result.outputs().getAsJsonObject("history");
        assertFalse(history.get("observed").getAsBoolean());
        assertEquals(0, history.get("count").getAsInt());
    }

    @Test
    void rejectsDuplicateOrConflictingStreamLocals() {
        var stream = WorkflowEventStream.duringRun(EVENT, "body", "history", ignored -> true);
        var inputs = List.of(WorkflowInput.required("body", WorkflowInput.Type.TEXT, "NPC"));
        var steps = List.of(WorkflowStep.of("wait", "maid:wait"));

        assertThrows(IllegalArgumentException.class, () -> new WorkflowDeclaration(
                CapabilityId.of("maid", "duplicate_stream"), "duplicate stream", inputs, steps, Map.of(), 5,
                true, ActorRef.Kind.BODY, List.of(), List.of(stream, stream)));
        assertThrows(IllegalArgumentException.class, () -> new WorkflowDeclaration(
                CapabilityId.of("maid", "conflicting_stream"), "conflicting stream", inputs,
                List.of(WorkflowStep.of("wait", "maid:wait").withUpdate("history", WorkflowValue.constant(1))),
                Map.of(), 5, true, ActorRef.Kind.BODY, List.of(), List.of(stream)));
    }

    @Test
    void closesNodeScopedStreamsWhenTheirNodeFinishes() throws Exception {
        installWait();
        install("retreat", (context, args) -> CompletableFuture.completedFuture(success()));
        var stream = WorkflowEventStream.duringRun(EVENT, "body", "history", ignored -> true).during("wait");
        var declaration = new WorkflowDeclaration(CapabilityId.of("maid", "scoped_stream"), "record while waiting",
                List.of(WorkflowInput.required("body", WorkflowInput.Type.TEXT, "NPC")),
                List.of(WorkflowStep.of("wait", "maid:wait"), WorkflowStep.of("done", "maid:retreat")),
                Map.of("history", WorkflowValue.local("history")), 5, true, ActorRef.Kind.BODY, List.of(), List.of(stream));
        var running = WorkflowExecutor.run(declaration, bodyArgs(), CALLER, ToolSide.SERVER, CancellationSignal.NEVER);
        started.get(2, TimeUnit.SECONDS);

        publish(9);
        receipt.complete(success());
        var result = running.get(2, TimeUnit.SECONDS);
        assertTrue(result.completed(), result.failure());
        assertFalse(server.hasSubscribers());
        publish(7);
        assertEquals(1, result.outputs().getAsJsonObject("history").get("count").getAsInt());
    }

    @Test
    void aRecordOnlyUnloadEventDoesNotInterruptTheWorkflow() throws Exception {
        record Body(String id, String ownerModule, boolean operator, ActorPosition position,
                    Set<EntityCapability> capabilities) implements EntityActor {}
        var body = new Body("npc-a", CALLER.id(), false, new ActorPosition("world", 0, 0, 0), Set.of());
        var unregister = EntityActors.register(id -> body.id().equals(id) ? Optional.of(body) : Optional.empty());
        installWait();
        var stream = WorkflowEventStream.duringRun(WorldEventTypes.EVENT_BODY_UNLOADED, "body", "history",
                ignored -> true);
        var declaration = declaration(List.of(stream), Map.of("history", WorkflowValue.local("history")));
        try {
            var running = WorkflowExecutor.run(declaration, bodyArgs(), CALLER, ToolSide.SERVER, CancellationSignal.NEVER);
            var actionCancellation = started.get(2, TimeUnit.SECONDS);

            server.publish(new WorldEventPayload(WorldEventTypes.EVENT_BODY_UNLOADED, "owner-a", "world",
                    Map.of(WorldEventTypes.VALUE_ENTITY_UUID, "npc-a"), 1));
            assertFalse(actionCancellation.isCancelled());
            receipt.complete(success());

            var result = running.get(2, TimeUnit.SECONDS);
            assertTrue(result.completed(), result.failure());
            assertEquals(1, result.outputs().getAsJsonObject("history").get("count").getAsInt());
        } finally {
            unregister.run();
        }
    }

    private WorkflowDeclaration declaration(List<WorkflowEventStream> streams, Map<String, WorkflowValue> outputs) {
        return new WorkflowDeclaration(CapabilityId.of("maid", "stream"), "record events",
                List.of(WorkflowInput.required("body", WorkflowInput.Type.TEXT, "NPC")),
                List.of(WorkflowStep.of("wait", "maid:wait")), outputs, 5, true, ActorRef.Kind.BODY,
                List.of(), streams);
    }

    private JsonObject bodyArgs() {
        var args = new JsonObject();
        args.addProperty("body", "npc-a");
        return args;
    }

    private void installWait() {
        install("wait", (context, args) -> {
            started.complete(context.cancellation());
            return receipt;
        });
    }

    private void install(String name, CapabilityHandler handler) {
        var attributes = new JsonObject();
        attributes.addProperty("share", "all");
        CapabilityCatalog.register(new CapabilityDescriptor(CapabilityId.of("maid", name), CapabilityKind.of("test"),
                CapabilityBinding.LOCAL, name, ToolSide.SERVER, ToolPermission.EVERYONE, "maid", attributes), handler);
    }

    private void publish(int stamina) {
        server.publish(new WorldEventPayload(EVENT, "owner-a", "world",
                Map.of("entityUuid", "npc-a", "stamina", String.valueOf(stamina)), stamina));
    }

    private static JsonObject success() {
        var result = new JsonObject();
        result.addProperty("ok", true);
        return result;
    }
}
