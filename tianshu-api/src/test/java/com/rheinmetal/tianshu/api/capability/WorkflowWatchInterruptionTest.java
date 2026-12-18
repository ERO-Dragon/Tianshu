package com.rheinmetal.tianshu.api.capability;

import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.api.entity.ActionOutcome;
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
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Watching a node that is already in flight.
 *
 * <p>The heartbeat here hands its task to the test thread instead of running it inline. That matters: a probe answers
 * asynchronously, while a real action lasts many ticks, so the interesting case is "the watch fires first, the action
 * stops afterwards" — not a port that settles the node in the same tick and wins a race no real action has.</p>
 */
class WorkflowWatchInterruptionTest {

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
    void aSuccessfulActionCanYieldToTheWatch() throws Exception {
        assertInterruptedReceipt(answer("{}").join(), true);
    }

    @Test
    void anAcknowledgedCancellationCanYieldToTheWatch() throws Exception {
        assertInterruptedReceipt(failure("CANCELLED"), true);
    }

    @Test
    void aRealActionFailureWinsOverTheWatch() throws Exception {
        assertInterruptedReceipt(failure("PATH_BLOCKED"), false);
    }

    @Test
    void aTimeoutCannotConfirmARequestedStop() throws Exception {
        assertInterruptedReceipt(failure("TIMEOUT"), false);
    }

    private static JsonObject failure(String code) {
        JsonObject receipt = new JsonObject();
        receipt.addProperty("ok", false);
        receipt.addProperty("code", code);
        receipt.addProperty("message", "action stopped");
        return receipt;
    }

    private void assertInterruptedReceipt(JsonObject receipt, boolean shouldRedirect) throws Exception {
        var report = new JsonObject();
        report.addProperty("subject", "BODY");
        ActionOutcome outcome = receipt.get("ok").getAsBoolean() ? ActionOutcome.DONE
                : switch (receipt.get("code").getAsString()) {
                    case "CANCELLED" -> ActionOutcome.STOPPED;
                    case "TIMEOUT" -> ActionOutcome.TIMED_OUT;
                    default -> ActionOutcome.FAILED;
                };
        report.addProperty("outcome", outcome.name());
        JsonObject payload = receipt.has("result") ? receipt.getAsJsonObject("result") : receipt;
        payload.add("report", report);
        CompletableFuture<JsonObject> digging = new CompletableFuture<>();
        AtomicInteger treatments = new AtomicInteger();
        var started = new CompletableFuture<CancellationSignal>();
        register("test:dig", (context, args) -> {
            started.complete(context.cancellation());
            return digging;
        });
        register("test:treat", (context, args) -> {
            assertEquals(report, args.get("previous"));
            treatments.incrementAndGet();
            return answer("{\"rested\":true}");
        });
        register("test:health", (context, args) -> answer("{\"fired\":true}"));

        AtomicReference<Runnable> pending = new AtomicReference<>();
        TianshuRuntimePorts.register(ServerTickPort.class, task -> {
            pending.set(task);
            return () -> {
            };
        });

        WorkflowDeclaration plan = new WorkflowDeclaration(CapabilityId.parse("test:watched"), "watched",
                List.of(WorkflowStep.of("dig", "test:dig")
                                .watchedBy(NodeWatch.of("test:health"))
                                .guardedBy(WorkflowCondition.compare(WorkflowValue.constant(1),
                                        WorkflowCondition.Op.GT, WorkflowValue.constant(0)), "treat")
                                .thenEnd(),
                        WorkflowStep.of("treat", "test:treat")
                                .withArg("previous", WorkflowValue.nodeField("dig", "report")).thenEnd()),
                Map.of("observed", WorkflowValue.nodePath("dig", "report", "outcome")), 10, true);

        CompletableFuture<WorkflowRun> running = WorkflowExecutor.run(plan, new JsonObject(), CALLER, ToolSide.SERVER,
                CancellationSignal.NEVER);
        var signal = started.get(2, TimeUnit.SECONDS);
        pending.getAndSet(null).run();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (!signal.isCancelled() && System.nanoTime() < deadline) {
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
        }
        assertTrue(signal.isCancelled());
        assertEquals(0, treatments.get(), "the old action still owns the slot");
        digging.complete(receipt);
        WorkflowRun run = running.get(2, TimeUnit.SECONDS);
        assertEquals(shouldRedirect, run.completed(), run.failure());
        assertEquals(shouldRedirect ? 1 : 0, treatments.get());
        assertEquals(shouldRedirect ? WorkflowRun.Exit.INTERRUPTED : WorkflowRun.Exit.FAILED, run.records().get(0).exit());
        assertEquals(shouldRedirect ? 2 : 1, run.records().size());
        assertEquals(outcome.name(), run.outputs().get("observed").getAsString());
        if (!shouldRedirect) {
            assertEquals(outcome, run.report().outcome());
        }
        if (receipt.has("code")) {
            assertTrue(run.records().get(0).detail().contains(receipt.get("code").getAsString()));
        }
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
