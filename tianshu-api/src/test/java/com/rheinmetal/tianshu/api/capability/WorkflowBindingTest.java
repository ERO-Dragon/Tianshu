package com.rheinmetal.tianshu.api.capability;

import com.google.gson.JsonArray;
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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Data binding: what a workflow accepts, where each node's arguments come from, and what it returns.
 *
 * <p>The point of these tests is the boundary the channel promises — a call is refused before the world moves, a
 * reference can only read something that already exists, and a run reports its declared outputs.</p>
 */
class WorkflowBindingTest {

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
    void anInputReachesTheNodeThatReadsIt() {
        AtomicReference<JsonObject> seen = new AtomicReference<>();
        register("test:scan", "provider-a", (context, args) -> {
            seen.set(args);
            return answer(result("target", "iron_ore"));
        });
        WorkflowDeclaration plan = new WorkflowDeclaration(CapabilityId.parse("test:gather"), "mines ore",
                List.of(WorkflowInput.required("ore", WorkflowInput.Type.TEXT, "what to look for")),
                List.of(WorkflowStep.of("scan", "test:scan").withArg("block", WorkflowValue.input("ore"))),
                Map.<String, WorkflowValue>of(), 10, true);

        WorkflowRun run = run(plan, args("ore", "iron_ore"));

        assertTrue(run.completed(), run.failure());
        assertEquals("iron_ore", seen.get().get("block").getAsString(),
                "the node is called with the caller's value, not with a copy baked into the declaration");
    }

    @Test
    void aNodeFieldIsReadByTheNodeThatAsksForIt() {
        register("test:scan", "provider-a", (context, args) -> answer(result("target", "the ore")));
        AtomicReference<JsonObject> seen = new AtomicReference<>();
        register("test:walk", "provider-b", (context, args) -> {
            seen.set(args);
            return answer(result("arrived", true));
        });
        WorkflowDeclaration plan = new WorkflowDeclaration(CapabilityId.parse("test:gather"), "mines ore",
                List.of(WorkflowStep.of("scan", "test:scan"),
                        WorkflowStep.of("walk", "test:walk")
                                .withArg("position", WorkflowValue.nodeField("scan", "target"))),
                Map.<String, WorkflowValue>of("where", WorkflowValue.nodeField("scan", "target")), 10, true);

        WorkflowRun run = run(plan, new JsonObject());

        assertTrue(run.completed(), run.failure());
        assertEquals("the ore", seen.get().get("position").getAsString());
        assertEquals("the ore", run.outputs().get("where").getAsString(),
                "the declared output is assembled from the node that produced it");
    }

    @Test
    void aMissingRequiredInputIsRefusedBeforeAnyNodeRuns() {
        AtomicInteger calls = new AtomicInteger();
        register("test:scan", "provider-a", (context, args) -> {
            calls.incrementAndGet();
            return answer(result("target", "x"));
        });
        WorkflowDeclaration plan = new WorkflowDeclaration(CapabilityId.parse("test:gather"), "mines ore",
                List.of(WorkflowInput.required("ore", WorkflowInput.Type.TEXT, "what to look for")),
                List.of(WorkflowStep.of("scan", "test:scan").withArg("block", WorkflowValue.input("ore"))),
                Map.<String, WorkflowValue>of(), 10, true);

        WorkflowRun run = run(plan, new JsonObject());

        assertFalse(run.ok());
        assertTrue(run.rejected(), "the refusal happens before the first node");
        assertEquals(0, calls.get(), "the world is untouched");
        assertTrue(run.failure().contains("ore"), run.failure());
    }

    @Test
    void aMistypedInputIsRefusedBeforeAnyNodeRuns() {
        AtomicInteger calls = new AtomicInteger();
        register("test:scan", "provider-a", (context, args) -> {
            calls.incrementAndGet();
            return answer(result("target", "x"));
        });
        WorkflowDeclaration plan = new WorkflowDeclaration(CapabilityId.parse("test:gather"), "mines ore",
                List.of(WorkflowInput.required("count", WorkflowInput.Type.INTEGER, "how many")),
                List.of(WorkflowStep.of("scan", "test:scan").withArg("count", WorkflowValue.input("count"))),
                Map.<String, WorkflowValue>of(), 10, true);

        WorkflowRun run = run(plan, args("count", "eight"));

        assertTrue(run.rejected());
        assertEquals(0, calls.get());
        assertTrue(run.failure().contains("count"), run.failure());
    }

    @Test
    void aQuotedNumberIsAcceptedButAFractionIsNot() {
        AtomicReference<JsonObject> seen = new AtomicReference<>();
        register("test:scan", "provider-a", (context, args) -> {
            seen.set(args);
            return answer(result("target", "x"));
        });
        WorkflowDeclaration plan = new WorkflowDeclaration(CapabilityId.parse("test:gather"), "mines ore",
                List.of(WorkflowInput.required("count", WorkflowInput.Type.INTEGER, "how many")),
                List.of(WorkflowStep.of("scan", "test:scan").withArg("count", WorkflowValue.input("count"))),
                Map.<String, WorkflowValue>of(), 10, true);

        assertTrue(run(plan, args("count", "8")).completed(), "a model that writes 8 as text means 8");
        assertEquals(8, seen.get().get("count").getAsInt());
        Runnable remove = WorkflowInstaller.install(plan, CALLER.id(), ToolSide.SERVER, ToolPermission.EVERYONE);
        try {
            var publicCall = CapabilityCatalog.invoke(plan.id(), args("count", "8"), CALLER, ToolSide.SERVER).join();
            assertTrue(publicCall.get("ok").getAsBoolean(), publicCall.toString());
            assertEquals(8, seen.get().get("count").getAsInt());
        } finally {
            remove.run();
        }
        assertTrue(run(plan, args("count", "9223372036854775808")).rejected());
        assertTrue(run(plan, args("count", 1.5)).rejected(), "half a block is not a count");
    }

    @Test
    void aDefaultStandsinForAnOmittedInput() {
        AtomicReference<JsonObject> seen = new AtomicReference<>();
        register("test:scan", "provider-a", (context, args) -> {
            seen.set(args);
            return answer(result("target", "x"));
        });
        WorkflowDeclaration plan = new WorkflowDeclaration(CapabilityId.parse("test:gather"), "mines ore",
                List.of(WorkflowInput.optional("radius", WorkflowInput.Type.INTEGER, 4, "how far"),
                        WorkflowInput.choice("mode", List.of("nearest", "any"), "nearest", "how to choose")),
                List.of(WorkflowStep.of("scan", "test:scan")
                        .withArg("radius", WorkflowValue.input("radius"))
                        .withArg("mode", WorkflowValue.input("mode"))),
                Map.<String, WorkflowValue>of(), 10, true);

        assertTrue(run(plan, new JsonObject()).completed());
        assertEquals(4, seen.get().get("radius").getAsInt());
        assertEquals("nearest", seen.get().get("mode").getAsString());
        assertTrue(run(plan, args("mode", "elsewhere")).rejected(), "a value outside the declared set is refused");
    }

    @Test
    void aFieldTheResultDoesNotHaveFailsTheNodeThatReadIt() {
        register("test:scan", "provider-a", (context, args) -> answer(result("target", "x")));
        register("test:walk", "provider-b", (context, args) -> answer(result("arrived", true)));
        WorkflowDeclaration plan = new WorkflowDeclaration(CapabilityId.parse("test:gather"), "mines ore",
                List.of(WorkflowStep.of("scan", "test:scan"),
                        WorkflowStep.of("walk", "test:walk")
                                .withArg("position", WorkflowValue.nodeField("scan", "destination"))),
                Map.<String, WorkflowValue>of(), 10, true);

        WorkflowRun run = run(plan, new JsonObject());

        assertFalse(run.ok());
        assertEquals(1, run.failedStep());
        assertTrue(run.failure().contains("destination"), run.failure());
        assertTrue(run.failure().contains("scan"), "the message names the source: " + run.failure());
        assertTrue(run.failure().contains("walk"), "and the node that asked for it: " + run.failure());
    }

    @Test
    void localStateCarriesAValueIntoTheNextNode() {
        register("test:scan", "provider-a", (context, args) -> answer(result("harvested", 3)));
        AtomicReference<JsonObject> seen = new AtomicReference<>();
        register("test:walk", "provider-b", (context, args) -> {
            seen.set(args);
            return answer(result("arrived", true));
        });
        WorkflowDeclaration plan = new WorkflowDeclaration(CapabilityId.parse("test:gather"), "mines ore",
                List.of(WorkflowStep.of("scan", "test:scan")
                                .withUpdate("so-far", WorkflowValue.nodeField("scan", "harvested")),
                        WorkflowStep.of("walk", "test:walk")
                                .withArg("carrying", WorkflowValue.local("so-far"))),
                Map.<String, WorkflowValue>of(), 10, true);

        WorkflowRun run = run(plan, new JsonObject());

        assertTrue(run.completed(), run.failure());
        assertEquals(3, seen.get().get("carrying").getAsInt());
    }

    @Test
    void aLocalReferenceCanSelectNestedEventFields() {
        WorkflowValue parsed = WorkflowValue.parse(com.google.gson.JsonParser.parseString(
                "{\"$local\":\"incident\",\"$field\":[\"values\",\"entityUuid\"]}"));

        assertEquals(WorkflowValue.localPath("incident", "values", "entityUuid"), parsed);
    }

    @Test
    void aDeclarationThatReadsSomethingImpossibleIsRefusedWhenItIsWritten() {
        CapabilityId id = CapabilityId.parse("test:gather");
        IllegalArgumentException unknownInput = assertThrows(IllegalArgumentException.class,
                () -> new WorkflowDeclaration(id, "mines ore",
                        List.of(WorkflowStep.of("scan", "test:scan").withArg("block", WorkflowValue.input("ore"))),
                        Map.<String, WorkflowValue>of(), 10, true));
        assertTrue(unknownInput.getMessage().contains("ore"), unknownInput.getMessage());

        IllegalArgumentException backwards = assertThrows(IllegalArgumentException.class,
                () -> new WorkflowDeclaration(id, "mines ore",
                        List.of(WorkflowStep.of("walk", "test:walk")
                                        .withArg("position", WorkflowValue.nodeField("scan", "target")),
                                WorkflowStep.of("scan", "test:scan")),
                        Map.<String, WorkflowValue>of(), 10, true));
        assertTrue(backwards.getMessage().contains("does not run before it"), backwards.getMessage());

        IllegalArgumentException unknownLocal = assertThrows(IllegalArgumentException.class,
                () -> new WorkflowDeclaration(id, "mines ore",
                        List.of(WorkflowStep.of("walk", "test:walk")
                                .withArg("carrying", WorkflowValue.local("nothing-wrote-me"))),
                        Map.<String, WorkflowValue>of(), 10, true));
        assertTrue(unknownLocal.getMessage().contains("nothing-wrote-me"), unknownLocal.getMessage());

        IllegalArgumentException duplicateNode = assertThrows(IllegalArgumentException.class,
                () -> new WorkflowDeclaration(id, "mines ore",
                        List.of(WorkflowStep.of("scan", "test:scan"), WorkflowStep.of("scan", "test:walk")),
                        Map.<String, WorkflowValue>of(), 10, true));
        assertTrue(duplicateNode.getMessage().contains("two nodes"), duplicateNode.getMessage());
    }

    @Test
    void theSchemaIsGeneratedFromTheDeclaration() {
        WorkflowDeclaration plan = new WorkflowDeclaration(CapabilityId.parse("test:gather"), "mines ore",
                List.of(WorkflowInput.required("ore", WorkflowInput.Type.TEXT, "what to look for"),
                        WorkflowInput.choice("mode", List.of("nearest", "any"), "nearest", "how to choose")),
                List.of(WorkflowStep.of("scan", "test:scan")), Map.<String, WorkflowValue>of(), 10, true);

        JsonObject schema = plan.argsSchema();
        assertEquals("object", schema.get("type").getAsString());
        JsonObject properties = schema.getAsJsonObject("properties");
        assertEquals("string", properties.getAsJsonObject("ore").get("type").getAsString());
        JsonArray required = schema.getAsJsonArray("required");
        assertEquals(1, required.size());
        assertEquals("ore", required.get(0).getAsString());
        JsonArray allowed = properties.getAsJsonObject("mode").getAsJsonArray("enum");
        assertEquals(2, allowed.size());
        assertEquals("nearest", properties.getAsJsonObject("mode").get("default").getAsString());
        assertFalse(schema.get("additionalProperties").getAsBoolean());
    }

    @Test
    void aStepWithoutANameIsAddressableByPosition() {
        WorkflowDeclaration plan = new WorkflowDeclaration(CapabilityId.parse("test:gather"), "mines ore",
                List.of(WorkflowStep.of("test:scan"), WorkflowStep.of("naming", "test:walk")),
                Map.<String, WorkflowValue>of(), 10, true);

        assertEquals("step1", plan.steps().get(0).name());
        assertEquals("naming", plan.steps().get(1).name());
        assertEquals(CapabilityId.parse("test:walk"), plan.node("naming").capability());
        assertThrows(IllegalArgumentException.class, () -> plan.node("nope"));
    }

    private static WorkflowRun run(WorkflowDeclaration plan, JsonObject args) {
        return WorkflowExecutor.run(plan, args, CALLER, ToolSide.SERVER, CancellationSignal.NEVER).join();
    }

    private static JsonObject args(String key, Object value) {
        JsonObject args = new JsonObject();
        if (value instanceof Number number) {
            args.addProperty(key, number);
        } else if (value instanceof Boolean flag) {
            args.addProperty(key, flag);
        } else {
            args.addProperty(key, String.valueOf(value));
        }
        return args;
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
