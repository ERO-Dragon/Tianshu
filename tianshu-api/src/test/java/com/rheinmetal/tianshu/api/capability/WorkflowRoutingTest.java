package com.rheinmetal.tianshu.api.capability;

import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.api.tool.CancellationSignal;
import com.rheinmetal.tianshu.api.tool.RunBudget;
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
 * Routes: a node decides where the run goes next, a plan may come back through a node, and the run still ends — either
 * because a route says so or because its budget is gone.
 */
class WorkflowRoutingTest {

    private static final ToolCaller CALLER = ToolCaller.agent("tianshu", false, ToolAutonomy.CONSERVATIVE);

    @BeforeEach
    void subscribe() {
        CapabilitySubscriptions.declare(CALLER.id(), CapabilitySubscription.atomicFrom("provider-a", "provider-b"));
    }

    @AfterEach
    void cleanUp() {
        CapabilitySubscriptions.withdraw(CALLER.id());
        CapabilityCatalog.unregister(CapabilityId.parse("test:scan"));
        CapabilityCatalog.unregister(CapabilityId.parse("test:walk"));
    }

    @Test
    void aConditionalRouteSendsTheRunToTheNodeItNames() {
        register("test:scan", "provider-a", (context, args) -> answer(result("hits", 1)));
        AtomicInteger walks = new AtomicInteger();
        register("test:walk", "provider-b", (context, args) -> {
            walks.incrementAndGet();
            return answer(result("arrived", true));
        });
        WorkflowDeclaration plan = routed(
                WorkflowStep.of("scan", "test:scan")
                        .withRoute("", WorkflowCondition.compare(WorkflowValue.nodeField("scan", "hits"),
                                WorkflowCondition.Op.EQ, WorkflowValue.constant(0)))
                        .thenGoTo("walk"),
                WorkflowStep.of("walk", "test:walk").thenEnd());

        WorkflowRun run = run(plan);

        assertTrue(run.completed(), run.failure());
        assertEquals(1, walks.get(), "the walk ran despite being second: the fallback decided, not the order");
    }

    @Test
    void aSelfLoopRunsUntilItsConditionIsSatisfied() {
        AtomicInteger passes = new AtomicInteger();
        register("test:scan", "provider-a", (context, args) -> {
            int now = passes.incrementAndGet();
            return answer(result("hits", now));
        });
        WorkflowDeclaration plan = routed(
                WorkflowStep.of("scan", "test:scan")
                        .withUpdate("rounds", WorkflowValue.nodeField("scan", "hits"))
                        .withRoute("scan", WorkflowCondition.compare(WorkflowValue.local("rounds"),
                                WorkflowCondition.Op.LT, WorkflowValue.constant(3)))
                        .thenEnd());

        WorkflowRun run = run(plan);

        assertTrue(run.completed(), run.failure());
        assertEquals(3, passes.get(), "the node came back to itself twice and then took the fallback");
        assertEquals(3, run.executedSteps());
    }

    @Test
    void aLoopThatNeverSatisfiesItsConditionIsStoppedByTheBudget() {
        AtomicInteger passes = new AtomicInteger();
        register("test:scan", "provider-a", (context, args) -> {
            passes.incrementAndGet();
            return answer(result("hits", 99));
        });
        WorkflowDeclaration plan = new WorkflowDeclaration(CapabilityId.parse("test:plan"), "loops forever",
                List.of(WorkflowStep.of("scan", "test:scan")
                        .withRoute("scan", WorkflowCondition.compare(WorkflowValue.nodeField("scan", "hits"),
                                WorkflowCondition.Op.GE, WorkflowValue.constant(0)))
                        .thenEnd()),
                Map.<String, WorkflowValue>of(), 10, true);

        WorkflowRun run = WorkflowExecutor.run(plan, new JsonObject(), CALLER, ToolSide.SERVER,
                CancellationSignal.NEVER, RunBudget.of(4, null, "test")).join();

        assertFalse(run.ok());
        assertTrue(run.failure().contains("ran out of steps"), run.failure());
        assertEquals(4, passes.get(), "the node ran exactly as many times as the budget allowed");
        assertTrue(run.failure().contains("scan"), "the failure names the node it stopped on: " + run.failure());
    }

    @Test
    void aPlainLinearPlanIsUnaffectedByAnyOfThis() {
        AtomicInteger calls = new AtomicInteger();
        register("test:scan", "provider-a", (context, args) -> {
            calls.incrementAndGet();
            return answer(result("hits", 1));
        });
        register("test:walk", "provider-b", (context, args) -> {
            calls.incrementAndGet();
            return answer(result("arrived", true));
        });
        WorkflowDeclaration plan = new WorkflowDeclaration(CapabilityId.parse("test:plan"), "linear",
                List.of(WorkflowStep.of("scan", "test:scan"), WorkflowStep.of("walk", "test:walk")),
                Map.<String, WorkflowValue>of(), 10, true);

        WorkflowRun run = run(plan);

        assertTrue(run.completed(), run.failure());
        assertEquals(2, calls.get());
    }

    @Test
    void aRouteToANodeThatDoesNotExistIsRefusedWhenThePlanIsWritten() {
        IllegalArgumentException broken = assertThrows(IllegalArgumentException.class,
                () -> routed(WorkflowStep.of("scan", "test:scan").thenGoTo("nowhere")));
        assertTrue(broken.getMessage().contains("nowhere"), broken.getMessage());
    }

    @Test
    void aRoutedNodeNeedsAFallbackSoTheRunCannotFallOffTheGraph() {
        IllegalArgumentException noFallback = assertThrows(IllegalArgumentException.class,
                () -> routed(WorkflowStep.of("scan", "test:scan")
                        .withRoute("scan", WorkflowCondition.compare(WorkflowValue.nodeField("scan", "hits"),
                                WorkflowCondition.Op.LT, WorkflowValue.constant(3)))));
        assertTrue(noFallback.getMessage().contains("fallback"), noFallback.getMessage());
    }

    @Test
    void aPlanThatCanNeverFinishIsRefused() {
        IllegalArgumentException endless = assertThrows(IllegalArgumentException.class,
                () -> routed(WorkflowStep.of("scan", "test:scan").thenGoTo("scan")));
        assertTrue(endless.getMessage().contains("route to the end"), endless.getMessage());
    }

    @Test
    void mixingRoutedAndLinearNodesIsRefused() {
        IllegalArgumentException mixed = assertThrows(IllegalArgumentException.class,
                () -> routed(WorkflowStep.of("scan", "test:scan").thenEnd(), WorkflowStep.of("walk", "test:walk")));
        assertTrue(mixed.getMessage().contains("either linear or routed"), mixed.getMessage());
    }

    @Test
    void validatesGuardEdgesAndReadsBeforeDispatch() {
        var condition = WorkflowCondition.compare(WorkflowValue.constant(1), WorkflowCondition.Op.LT,
                WorkflowValue.constant(0));
        var scan = WorkflowStep.of("scan", "test:scan");
        assertThrows(IllegalArgumentException.class, () -> routed(scan.guardedBy(condition, "missing")));
        var readsLocal = WorkflowCondition.compare(WorkflowValue.local("count"), WorkflowCondition.Op.EQ,
                WorkflowValue.constant(1));
        assertThrows(IllegalArgumentException.class, () -> routed(scan.withUpdate("count", WorkflowValue.constant(1))
                .guardedBy(readsLocal, "")));
        assertThrows(IllegalArgumentException.class, () -> routed(scan.thenEnd().thenGoTo("scan")));

        var run = run(routed(scan.guardedBy(condition, "").thenGoTo("scan")));
        assertTrue(run.completed(), run.failure());
        assertEquals(WorkflowRun.Exit.SKIPPED, run.records().get(0).exit());
    }

    @Test
    void aBackEdgeDiscardsNodeResultsFromThePreviousIteration() {
        AtomicInteger passes = new AtomicInteger();
        register("test:scan", "provider-a", (context, args) -> answer(result("pass", passes.incrementAndGet())));
        register("test:walk", "provider-b", (context, args) -> answer(result("arrived", true)));
        var scan = WorkflowStep.of("scan", "test:scan")
                .withRoute("", WorkflowCondition.compare(WorkflowValue.nodeField("scan", "pass"),
                        WorkflowCondition.Op.GT, WorkflowValue.constant(1))).thenGoTo("walk");
        var plan = new WorkflowDeclaration(CapabilityId.parse("test:routed"), "two rounds",
                List.of(scan, WorkflowStep.of("walk", "test:walk").thenGoTo("scan")),
                Map.of("arrival", WorkflowValue.nodeField("walk", "arrived")), 10, false);
        var run = run(plan);
        assertFalse(run.completed());
        assertTrue(run.failure().contains("output 'arrival'"), run.failure());
        assertFalse(run.outputs().has("arrival"));
        assertEquals(3, run.records().size());
    }

    @Test
    void aStructuredConditionOperandReturnsANamedFailure() {
        var comparison = WorkflowCondition.compare(WorkflowValue.constant(new JsonObject()),
                WorkflowCondition.Op.EQ, WorkflowValue.constant("value"));
        var run = run(routed(WorkflowStep.of("scan", "test:scan").guardedBy(comparison, "")));
        assertFalse(run.completed());
        assertTrue(run.failure().contains("scalar"), run.failure());
        assertEquals(1, run.records().size());
    }

    private static WorkflowRun run(WorkflowDeclaration plan) {
        return WorkflowExecutor.run(plan, new JsonObject(), CALLER, ToolSide.SERVER, CancellationSignal.NEVER).join();
    }

    private static WorkflowDeclaration routed(WorkflowStep... steps) {
        return new WorkflowDeclaration(CapabilityId.parse("test:routed"), "a routed plan", List.of(steps),
                Map.<String, WorkflowValue>of(), 10, true);
    }

    private static String result(String key, Object value) {
        JsonObject result = new JsonObject();
        if (value instanceof Number number) {
            result.addProperty(key, number);
        } else if (value instanceof Boolean flag) {
            result.addProperty(key, flag);
        } else {
            result.addProperty(key, String.valueOf(value));
        }
        return result.toString();
    }

    private static CompletableFuture<JsonObject> answer(String resultJson) {
        JsonObject envelope = new JsonObject();
        envelope.addProperty("ok", true);
        envelope.add("result", com.google.gson.JsonParser.parseString(resultJson));
        return CompletableFuture.completedFuture(envelope);
    }

    private static void register(String id, String provider, CapabilityHandler handler) {
        CapabilityId capability = CapabilityId.parse(id);
        JsonObject attributes = new JsonObject();
        attributes.addProperty("share", "all");
        CapabilityCatalog.register(new CapabilityDescriptor(capability, CapabilityKind.of("test"),
                CapabilityBinding.LOCAL, "a test step", ToolSide.SERVER, ToolPermission.EVERYONE, provider,
                attributes), handler);
    }
}