package com.rheinmetal.tianshu.api.capability;

import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.api.assembly.ServerTickPort;
import com.rheinmetal.tianshu.api.assembly.TianshuRuntimePorts;
import com.rheinmetal.tianshu.api.tool.CancellationSignal;
import com.rheinmetal.tianshu.api.tool.ToolAutonomy;
import com.rheinmetal.tianshu.api.tool.ToolCaller;
import com.rheinmetal.tianshu.api.tool.ToolPermission;
import com.rheinmetal.tianshu.api.tool.ToolSide;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Watching the world while a node runs.
 *
 * <p>What is worth asserting here is not that a probe can be read — that is an ordinary capability call. It is that a
 * watch interrupts a node that is already in flight, that the run afterwards goes where the plan said instead of
 * pretending the node finished, and that a runtime without a heartbeat refuses rather than pretending to watch.</p>
 */
class WorkflowWatchTest {

    private static final ToolCaller CALLER = ToolCaller.agent("tianshu", false, ToolAutonomy.CONSERVATIVE);

    @BeforeEach
    void subscribe() {
        CapabilitySubscriptions.declare(CALLER.id(), CapabilitySubscription.atomicFrom("provider-a"));
        TianshuRuntimePorts.clear();
    }

    @AfterEach
    void cleanUp() {
        CapabilitySubscriptions.withdraw(CALLER.id());
        TianshuRuntimePorts.clear();
        CapabilityCatalog.unregister(CapabilityId.parse("test:dig"));
        CapabilityCatalog.unregister(CapabilityId.parse("test:treat"));
        CapabilityCatalog.unregister(CapabilityId.parse("test:health"));
    }

    @Test
    void aWatchThatNeverFiresChangesNothing() {
        CompletableFuture<JsonObject> digging = new CompletableFuture<>();
        AtomicInteger treatments = new AtomicInteger();
        register("test:dig", (context, args) -> digging);
        register("test:treat", (context, args) -> {
            treatments.incrementAndGet();
            return answer("{\"rested\":true}");
        });
        register("test:health", (context, args) -> answer("{\"fired\":false}"));
        installHeartbeat(1, digging);
        WorkflowDeclaration plan = routed(
                WorkflowStep.of("dig", "test:dig")
                        .watchedBy(NodeWatch.of("test:health"))
                        .guardedBy(WorkflowCondition.compare(WorkflowValue.constant(1),
                                WorkflowCondition.Op.GT, WorkflowValue.constant(0)), "treat")
                        .thenEnd(),
                WorkflowStep.of("treat", "test:treat").thenEnd());

        WorkflowRun run = run(plan);

        assertTrue(run.completed(), run.failure());
        assertEquals(0, treatments.get(), "a watch that never fires leaves the plan alone");
    }

    @Test
    void aWatchWithoutAHeartbeatIsRefusedWithAReason() {
        AtomicInteger dispatched = new AtomicInteger();
        register("test:dig", (context, args) -> {
            dispatched.incrementAndGet();
            return answer("{}");
        });
        register("test:treat", (context, args) -> answer("{\"rested\":true}"));
        register("test:health", (context, args) -> answer("{\"fired\":true}"));
        WorkflowDeclaration plan = routed(
                WorkflowStep.of("dig", "test:dig")
                        .watchedBy(NodeWatch.of("test:health"))
                        .guardedBy(WorkflowCondition.compare(WorkflowValue.constant(1),
                                WorkflowCondition.Op.GT, WorkflowValue.constant(0)), "treat")
                        .thenEnd(),
                WorkflowStep.of("treat", "test:treat").thenEnd());

        WorkflowRun run = run(plan);

        assertEquals(0, dispatched.get());
        assertFalse(run.ok(), "polling the world needs a server heartbeat, and saying so beats polling nothing");
        assertTrue(run.failure().contains("tick heartbeat"), run.failure());
    }

    @Test
    void aWatchWithoutAPlaceToGoIsRefusedWhenThePlanIsWritten() {
        IllegalArgumentException broken = assertThrows(IllegalArgumentException.class,
                () -> routed(WorkflowStep.of("dig", "test:dig").watchedBy(NodeWatch.of("test:health")).thenEnd()));
        assertTrue(broken.getMessage().contains("nowhere to go"), broken.getMessage());
    }

    @Test
    void aWriteCannotRunAsAnObservation() {
        AtomicInteger writes = new AtomicInteger();
        register("test:dig", (context, args) -> {
            writes.incrementAndGet();
            return answer("{}");
        });
        TianshuRuntimePorts.register(ServerTickPort.class, task -> () -> {});
        var node = WorkflowStep.of("dig", "test:dig").watchedBy(NodeWatch.of("test:dig"))
                .guardedBy(WorkflowCondition.always(), "dig").thenEnd();
        var run = run(routed(node));
        assertFalse(run.ok());
        assertTrue(run.failure().contains("read-only"), run.failure());
        assertEquals(0, writes.get());
    }

    @Test
    void theWatchIsReleasedWhenTheRunEnds() {
        CompletableFuture<JsonObject> digging = new CompletableFuture<>();
        register("test:dig", (context, args) -> digging);
        register("test:treat", (context, args) -> answer("{\"rested\":true}"));
        register("test:health", (context, args) -> answer("{\"fired\":false}"));
        java.util.concurrent.atomic.AtomicBoolean released = new java.util.concurrent.atomic.AtomicBoolean();
        // A heartbeat that never fires its task and hands back a canceller: the run must call it on the way out.
        TianshuRuntimePorts.register(ServerTickPort.class, task -> () -> released.set(true));
        WorkflowDeclaration plan = routed(
                WorkflowStep.of("dig", "test:dig")
                        .watchedBy(NodeWatch.of("test:health"))
                        .guardedBy(WorkflowCondition.compare(WorkflowValue.constant(1),
                                WorkflowCondition.Op.GT, WorkflowValue.constant(0)), "treat")
                        .thenEnd(),
                WorkflowStep.of("treat", "test:treat").thenEnd());

        var running = WorkflowExecutor.run(plan, CALLER, ToolSide.SERVER, CancellationSignal.NEVER);
        digging.complete(answer("{\"ore\":0}").join());
        WorkflowRun run = running.join();

        assertTrue(run.completed(), run.failure());
        assertTrue(released.get(), "a pending watch tick has to be cancelled when the run answers");
    }

    private static void installHeartbeat(int settleAfter, CompletableFuture<JsonObject> settle) {
        AtomicInteger ticks = new AtomicInteger();
        ServerTickPort port = task -> {
            int tick = ticks.incrementAndGet();
            if (tick > settleAfter) {
                return () -> {
                };
            }
            task.run();
            if (tick == settleAfter) {
                settle.complete(answer("{\"ore\":0}").join());
            }
            return () -> {
            };
        };
        TianshuRuntimePorts.register(ServerTickPort.class, port);
    }
    private static WorkflowRun run(WorkflowDeclaration plan) {
        return WorkflowExecutor.run(plan, new JsonObject(), CALLER, ToolSide.SERVER, CancellationSignal.NEVER).join();
    }

    private static WorkflowDeclaration routed(WorkflowStep... steps) {
        return new WorkflowDeclaration(CapabilityId.parse("test:watched"), "a watched plan", List.of(steps),
                Map.<String, WorkflowValue>of(), 10, true);
    }

    private static CompletableFuture<JsonObject> answer(String resultJson) {
        JsonObject envelope = new JsonObject();
        envelope.addProperty("ok", true);
        envelope.add("result", com.google.gson.JsonParser.parseString(resultJson));
        return CompletableFuture.completedFuture(envelope);
    }

    private static void register(String id, CapabilityHandler handler) {
        CapabilityId capability = CapabilityId.parse(id);
        JsonObject attributes = new JsonObject();
        attributes.addProperty("share", "all");
        attributes.addProperty("readOnly", id.equals("test:health"));
        CapabilityCatalog.register(new CapabilityDescriptor(capability, CapabilityKind.of("test"),
                CapabilityBinding.LOCAL, "a test step", ToolSide.SERVER, ToolPermission.EVERYONE, "provider-a",
                attributes), handler);
    }
}
