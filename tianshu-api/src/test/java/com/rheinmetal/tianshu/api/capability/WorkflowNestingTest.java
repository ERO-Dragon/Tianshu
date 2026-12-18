package com.rheinmetal.tianshu.api.capability;

import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.api.tool.CancellationSignal;
import com.rheinmetal.tianshu.api.tool.RunBudget;
import com.rheinmetal.tianshu.api.tool.ToolAutonomy;
import com.rheinmetal.tianshu.api.tool.ToolCaller;
import com.rheinmetal.tianshu.api.tool.ToolPermission;
import com.rheinmetal.tianshu.api.tool.ToolSide;
import com.rheinmetal.tianshu.api.tool.ToolError;
import com.rheinmetal.tianshu.api.tool.ToolException;
import com.rheinmetal.tianshu.api.tool.TianshuTools;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A plan inside a plan, and two plans at once.
 *
 * <p>Both are properties of the run rather than of one call: a nested workflow has to spend the outer run's steps, and
 * two runs of the same declaration have to keep their local state apart. Getting either wrong is invisible in a single
 * run, which is why they are asserted here.</p>
 */
class WorkflowNestingTest {

    private static final ToolCaller CALLER = ToolCaller.agent("tianshu", false, ToolAutonomy.CONSERVATIVE);

    @BeforeEach
    void subscribe() {
        CapabilitySubscriptions.declare(CALLER.id(), CapabilitySubscription.everythingFrom("provider-a"));
    }

    @AfterEach
    void cleanUp() {
        CapabilitySubscriptions.clear();
        TianshuTools.clearRateLimits();
        CapabilityCatalog.unregister(CapabilityId.parse("test:inner"));
        CapabilityCatalog.unregister(CapabilityId.parse("test:outer"));
        CapabilityCatalog.unregister(CapabilityId.parse("test:echo"));
        CapabilityCatalog.unregister(CapabilityId.parse("test:step"));
    }

    @Test
    void twoRunsOfTheSameDeclarationKeepTheirLocalStateApart() {
        register("test:echo", (context, args) -> answer("{\"seen\":\"" + args.get("tag").getAsString() + "\"}"));
        WorkflowDeclaration plan = new WorkflowDeclaration(CapabilityId.parse("test:outer"), "echoes its input",
                List.of(WorkflowInput.required("tag", WorkflowInput.Type.TEXT, "what to echo")),
                List.of(WorkflowStep.of("echo", "test:echo")
                        .withArg("tag", WorkflowValue.input("tag"))
                        .withUpdate("last", WorkflowValue.nodeField("echo", "seen"))),
                Map.of("answered", WorkflowValue.local("last")), 5, false);

        CompletableFuture<WorkflowRun> first = WorkflowExecutor.run(plan, args("tag", "alpha"), CALLER,
                ToolSide.SERVER, CancellationSignal.NEVER);
        CompletableFuture<WorkflowRun> second = WorkflowExecutor.run(plan, args("tag", "beta"), CALLER,
                ToolSide.SERVER, CancellationSignal.NEVER);
        CompletableFuture.allOf(first, second).join();

        assertEquals("alpha", first.join().outputs().get("answered").getAsString());
        assertEquals("beta", second.join().outputs().get("answered").getAsString(),
                "the second run must not read the first run's local state");
    }

    @Test
    void wrappedExecutionFailuresKeepTheirToolError() {
        register("test:step", (context, args) -> CompletableFuture.failedFuture(
                new ExecutionException(new ToolException(ToolError.NO_PERMISSION, "provider denied the action"))));
        var plan = new WorkflowDeclaration(CapabilityId.parse("test:outer"), "wrapped failure",
                List.of(WorkflowStep.of("attempt", "test:step")), Map.of(), 5, false);

        WorkflowRun result = WorkflowExecutor.run(plan, CALLER, ToolSide.SERVER, CancellationSignal.NEVER).join();

        assertEquals(ToolError.NO_PERMISSION, result.errorCode());
        assertTrue(result.failure().contains("provider denied the action"));
    }

    @Test
    void thePublishedEntryBudgetsForItsDeclaredChild() {
        register("test:step", (context, args) -> answer("{\"n\":1}"));
        var inner = new WorkflowDeclaration(CapabilityId.parse("test:inner"), "child",
                List.of(WorkflowStep.of("test:step"), WorkflowStep.of("test:step")), 5, false);
        var outer = new WorkflowDeclaration(CapabilityId.parse("test:outer"), "parent",
                List.of(WorkflowStep.of("test:inner")), 10, false);
        Runnable removeChild = WorkflowInstaller.install(inner, "provider-a", ToolSide.SERVER,
                ToolPermission.EVERYONE, CapabilitySharing.ALL);
        Runnable removeParent = WorkflowInstaller.install(outer, "provider-a", ToolSide.SERVER,
                ToolPermission.EVERYONE, CapabilitySharing.ALL);
        try {
            var receipt = CapabilityCatalog.invoke(outer.id(), new JsonObject(), CALLER, ToolSide.SERVER).join();
            assertTrue(receipt.get("ok").getAsBoolean(), receipt.toString());
            assertEquals(1, receipt.getAsJsonObject("result").get("executedSteps").getAsInt());
        } finally {
            removeParent.run();
            removeChild.run();
        }
    }

    @Test
    void nestingSharesTheLongActionsTimeAllowanceWithoutMultiplyingIt() {
        var step = CapabilityId.parse("test:step");
        JsonObject attributes = new JsonObject();
        attributes.addProperty("timeoutMillis", 70_001L);
        CapabilityCatalog.register(new CapabilityDescriptor(step, CapabilityKind.RESOURCE, CapabilityBinding.LOCAL,
                "slow action", ToolSide.SERVER, ToolPermission.EVERYONE, "provider-a", attributes),
                (context, args) -> answer("{}"));
        var inner = new WorkflowDeclaration(CapabilityId.parse("test:inner"), "child",
                List.of(WorkflowStep.of(step).costing(5)), 5, false);
        var outer = new WorkflowDeclaration(CapabilityId.parse("test:outer"), "parent",
                List.of(WorkflowStep.of("test:inner").costing(5)), 5, false);
        WorkflowInstaller.install(inner, "provider-a", ToolSide.SERVER, ToolPermission.EVERYONE);
        var budget = CapabilityCatalog.budgetFor(outer);
        assertEquals(2, budget.steps());
        assertEquals(71, budget.workSeconds());
        assertEquals(CapabilityCatalog.budgetFor(inner).time(), budget.time());
        assertTrue(WorkflowBudget.forPlan(outer).remainingNanos() > Duration.ofSeconds(70).toNanos());

        var limited = new WorkflowDeclaration(outer.id(), "short parent",
                List.of(WorkflowStep.of("test:inner").withTimeout(3)), 1, false);
        assertEquals(3, CapabilityCatalog.budgetFor(limited).workSeconds());
    }

    @Test
    void oversizedWaitsStayFiniteForBothTheRunAndItsReceipt() {
        var step = CapabilityId.parse("test:step");
        JsonObject attributes = new JsonObject();
        attributes.addProperty("timeoutMillis", Long.MAX_VALUE);
        CapabilityCatalog.register(new CapabilityDescriptor(step, CapabilityKind.RESOURCE, CapabilityBinding.LOCAL,
                "slow action", ToolSide.SERVER, ToolPermission.EVERYONE, "provider-a", attributes),
                (context, args) -> answer("{}"));
        var plan = new WorkflowDeclaration(CapabilityId.parse("test:outer"), "oversized",
                List.of(WorkflowStep.of(step)), 1, false);
        var budget = CapabilityCatalog.budgetFor(plan);
        long receipt = Duration.ofMillis(budget.callLimitMillis()).toNanos();
        assertTrue(receipt > budget.time().toNanos());
        long remaining = WorkflowBudget.forPlan(plan).remainingNanos();
        assertTrue(remaining > 0 && remaining < receipt);
    }

    @Test
    void aNestedWorkflowSpendsTheOuterRunsSteps() {
        AtomicInteger innerSteps = new AtomicInteger();
        register("test:step", (context, args) -> {
            innerSteps.incrementAndGet();
            return answer("{\"n\":" + innerSteps.get() + "}");
        });
        WorkflowDeclaration inner = new WorkflowDeclaration(CapabilityId.parse("test:inner"), "two steps",
                List.of(WorkflowStep.of("one", "test:step"), WorkflowStep.of("two", "test:step")),
                Map.<String, WorkflowValue>of(), 5, false);
        Runnable installed = WorkflowInstaller.install(inner, "provider-a", ToolSide.SERVER,
                ToolPermission.EVERYONE, CapabilitySharing.ALL);
        try {
            JsonObject answer = TianshuTools.callJson(com.rheinmetal.tianshu.api.tool.ToolId.parse("test:inner"),
                    new JsonObject(), CALLER, ToolSide.SERVER, CancellationSignal.NEVER,
                    RunBudget.of(1, null, "outer")).join();

            org.junit.jupiter.api.Assertions.assertFalse(answer.get("ok").getAsBoolean(),
                    "one step cannot cover both of the inner plan nodes: " + answer);
            org.junit.jupiter.api.Assertions.assertEquals(1, innerSteps.get(),
                    "the inner plan spends the outer run account, it cannot open its own");
        } finally {
            installed.run();
        }
    }

    @Test
    void aNestedRunFurtherThanTheDepthLimitIsRefusedWithAReason() {
        // The cap is what stops a recursive declaration; the check is on the budget the node is handed.
        RunBudget deep = RunBudget.of(100, Duration.ofSeconds(5), "deep");
        for (int level = 0; level < RunBudget.MAX_DEPTH; level++) {
            deep = deep.enter();
        }

        assertTrue(deep.enter() == null, "the next level is refused, and the workflow tool turns that into a message");
    }

    private static JsonObject args(String key, String value) {
        JsonObject args = new JsonObject();
        args.addProperty(key, value);
        return args;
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
