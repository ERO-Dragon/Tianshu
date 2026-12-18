package com.rheinmetal.tianshu.api.capability;

import com.google.gson.JsonObject;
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
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The node boundary: looking before acting, and a node that stops answering.
 *
 * <p>These are the cheap half of interruption — a condition checked before a node runs needs no subscription, and it is
 * what a plan actually uses ("is the inventory full", "is there anything left to mine"). The node timeout is the other
 * half of the same idea: a node that never answers must not hold the whole run.</p>
 */
class WorkflowGuardTest {

    private static final ToolCaller CALLER = ToolCaller.agent("tianshu", false, ToolAutonomy.CONSERVATIVE);

    @BeforeEach
    void subscribe() {
        CapabilitySubscriptions.declare(CALLER.id(), CapabilitySubscription.atomicFrom("provider-a"));
    }

    @AfterEach
    void cleanUp() {
        CapabilitySubscriptions.withdraw(CALLER.id());
        CapabilityCatalog.unregister(CapabilityId.parse("test:machine"));
        CapabilityCatalog.unregister(CapabilityId.parse("test:rest"));
        CapabilityCatalog.unregister(CapabilityId.parse("test:stuck"));
    }

    @Test
    void aGuardThatDoesNotHoldSkipsTheNodeAndGoesWhereItSaid() {
        AtomicInteger mining = new AtomicInteger();
        AtomicInteger resting = new AtomicInteger();
        register("test:machine", (context, args) -> {
            mining.incrementAndGet();
            return answer("{\"ore\":0}");
        });
        register("test:rest", (context, args) -> {
            resting.incrementAndGet();
            return answer("{\"rested\":true}");
        });
        WorkflowDeclaration plan = routed(
                WorkflowStep.of("mine", "test:machine")
                        .guardedBy(WorkflowCondition.compare(WorkflowValue.constant(0),
                                WorkflowCondition.Op.GT, WorkflowValue.constant(0)), "settle")
                        .thenEnd(),
                WorkflowStep.of("settle", "test:rest").thenEnd());

        WorkflowRun run = run(plan);

        assertTrue(run.completed(), run.failure());
        assertEquals(0, mining.get(), "the guarded node did not run");
        assertEquals(1, resting.get(), "the run went where the guard said to go when it does not hold");
        assertTrue(run.records().get(0).detail().contains("skipped"), run.records().toString());
    }

    @Test
    void aGuardThatHoldsLetsTheNodeRun() {
        AtomicInteger mining = new AtomicInteger();
        register("test:machine", (context, args) -> {
            mining.incrementAndGet();
            return answer("{\"ore\":1}");
        });
        WorkflowDeclaration plan = routed(WorkflowStep.of("mine", "test:machine")
                .guardedBy(WorkflowCondition.compare(WorkflowValue.constant(1),
                        WorkflowCondition.Op.GT, WorkflowValue.constant(0)), "mine")
                .thenEnd());

        WorkflowRun run = run(plan);

        assertTrue(run.completed(), run.failure());
        assertEquals(1, mining.get());
    }

    @Test
    void aNodeThatStopsAnsweringFailsTheRunWithItsOwnName() {
        AtomicReference<CancellationSignal> stop = new AtomicReference<>();
        register("test:stuck", (context, args) -> {
            stop.set(context.cancellation());
            return new CompletableFuture<>();
        });
        WorkflowDeclaration plan = routed(WorkflowStep.of("stuck", "test:stuck").withTimeout(1).thenEnd());

        WorkflowRun run = run(plan);

        assertFalse(run.ok());
        assertTrue(run.failure().contains("stuck"), run.failure());
        assertTrue(run.failure().contains("no answer within 1s"), run.failure());
        assertTrue(run.unconfirmed(), "the action may still be running after its caller stopped waiting");
        assertNull(run.report(), "a non-terminal action cannot supply a final report");
        assertTrue(stop.get().isCancelled(), "the node deadline must reach the in-flight action");
    }

    @Test
    void aGuardedNodeNeedsItsSkipTargetToExist() {
        IllegalArgumentException broken = assertThrows(IllegalArgumentException.class,
                () -> routed(WorkflowStep.of("mine", "test:machine")
                        .guardedBy(WorkflowCondition.compare(WorkflowValue.constant(1),
                                WorkflowCondition.Op.GT, WorkflowValue.constant(0)), "nowhere")
                        .thenEnd()));
        assertTrue(broken.getMessage().contains("nowhere"), broken.getMessage());
    }

    @Test
    void aGuardCannotReadANodeThatHasNotRun() {
        IllegalArgumentException broken = assertThrows(IllegalArgumentException.class,
                () -> routed(WorkflowStep.of("mine", "test:machine")
                        .guardedBy(WorkflowCondition.compare(WorkflowValue.nodeField("mine", "ore"),
                                WorkflowCondition.Op.GT, WorkflowValue.constant(0)), "")
                        .thenEnd()));
        assertTrue(broken.getMessage().contains("does not run before it"), broken.getMessage());
    }

    private static WorkflowRun run(WorkflowDeclaration plan) {
        return WorkflowExecutor.run(plan, new JsonObject(), CALLER, ToolSide.SERVER, CancellationSignal.NEVER).join();
    }

    private static WorkflowDeclaration routed(WorkflowStep... steps) {
        return new WorkflowDeclaration(CapabilityId.parse("test:guarded"), "a guarded plan", List.of(steps),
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
        CapabilityCatalog.register(new CapabilityDescriptor(capability, CapabilityKind.of("test"),
                CapabilityBinding.LOCAL, "a test step", ToolSide.SERVER, ToolPermission.EVERYONE, "provider-a",
                attributes), handler);
    }
}
