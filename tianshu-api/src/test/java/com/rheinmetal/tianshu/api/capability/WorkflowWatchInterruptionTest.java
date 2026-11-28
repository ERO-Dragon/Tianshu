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
    void aWatchFiresAndTheRunGoesWhereThePlanSaid() {
        CompletableFuture<JsonObject> digging = new CompletableFuture<>();
        AtomicInteger treatments = new AtomicInteger();
        register("test:dig", (context, args) -> digging);
        register("test:treat", (context, args) -> {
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
                                .thenGoTo("treat"),
                        WorkflowStep.of("treat", "test:treat").thenEnd()),
                Map.<String, WorkflowValue>of(), 10, true);

        CompletableFuture<WorkflowRun> running = WorkflowExecutor.run(plan, new JsonObject(), CALLER, ToolSide.SERVER,
                CancellationSignal.NEVER);
        for (int tick = 0; tick < 40 && !running.isDone(); tick++) {
            Runnable task = pending.getAndSet(null);
            if (task != null) {
                task.run();
            }
            try {
                Thread.sleep(5);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        // The action stops after the watch has already asked it to.
        digging.complete(answer("{\"ore\":0}").join());

        WorkflowRun run = running.join();
        assertTrue(run.completed(), run.failure());
        assertEquals(1, treatments.get(), "the run went where the plan said when the watch fired");
        assertTrue(run.records().stream().anyMatch(record -> record.exit() == WorkflowRun.Exit.INTERRUPTED),
                "the trace says the node was left early: " + run.records());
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
