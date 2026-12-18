package com.rheinmetal.tianshu.api.agent;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.api.capability.CapabilityBinding;
import com.rheinmetal.tianshu.api.capability.CapabilityCatalog;
import com.rheinmetal.tianshu.api.capability.CapabilityChange;
import com.rheinmetal.tianshu.api.capability.CapabilityDescriptor;
import com.rheinmetal.tianshu.api.capability.CapabilityId;
import com.rheinmetal.tianshu.api.capability.CapabilityKind;
import com.rheinmetal.tianshu.api.capability.CapabilitySharing;
import com.rheinmetal.tianshu.api.capability.CapabilitySubscription;
import com.rheinmetal.tianshu.api.capability.CapabilitySubscriptions;
import com.rheinmetal.tianshu.api.capability.WorkflowDeclaration;
import com.rheinmetal.tianshu.api.capability.WorkflowInstaller;
import com.rheinmetal.tianshu.api.capability.WorkflowStep;
import com.rheinmetal.tianshu.api.tool.TianshuTool;
import com.rheinmetal.tianshu.api.tool.TianshuTools;
import com.rheinmetal.tianshu.api.tool.ToolCaller;
import com.rheinmetal.tianshu.api.tool.ToolCategory;
import com.rheinmetal.tianshu.api.tool.ToolContext;
import com.rheinmetal.tianshu.api.tool.ToolId;
import com.rheinmetal.tianshu.api.tool.ToolPermission;
import com.rheinmetal.tianshu.api.tool.ToolPolicy;
import com.rheinmetal.tianshu.api.tool.ToolSide;
import com.rheinmetal.tianshu.api.tool.ToolSpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentSessionTest {

    private static final ToolId TOOL = ToolId.of("test", "session.tool");
    private static final CapabilityId SKILL = CapabilityId.of("test", "session.skill");

    @AfterEach
    void clean() {
        TianshuTools.unregister(TOOL);
        CapabilityCatalog.unregister(SKILL);
        CapabilityCatalog.unregister(CapabilityId.of("test", "session.extra"));
        CapabilitySubscriptions.clear();
    }

    @Test
    void theSessionComposesDiscoveryInvocationReadsAndChanges() throws Exception {
        TianshuTools.registerBuiltin(new SessionTool(ToolPolicy.forCategory(ToolCategory.LOCAL)));
        CapabilityCatalog.register(new CapabilityDescriptor(SKILL, CapabilityKind.SKILL, CapabilityBinding.LOCAL,
                        "a test skill", ToolSide.CLIENT, ToolPermission.EVERYONE, "test", shared()),
                (context, args) -> {
                    JsonObject envelope = new JsonObject();
                    envelope.addProperty("ok", true);
                    envelope.addProperty("text", "skill body");
                    return CompletableFuture.completedFuture(envelope);
                });

        CapabilitySubscriptions.declare("tianshu", CapabilitySubscription.everythingFrom("test"));
        AgentSession session = AgentSession.client(ToolCaller.agent(false));
        assertTrue(session.tools().stream().anyMatch(spec -> spec.id().equals(TOOL)));
        assertTrue(session.capabilities().stream().anyMatch(row -> row.id().equals(SKILL)));

        JsonObject contract = session.describe();
        assertEquals(AgentSession.PROTOCOL, contract.get("protocol").getAsString());
        assertEquals(8, contract.getAsJsonObject("limits").get("maxInFlightPerCaller").getAsInt());
        assertTrue(contract.getAsJsonArray("tools").toString().contains(TOOL.toString()));

        JsonObject call = session.call(TOOL, new JsonObject()).get(2, TimeUnit.SECONDS);
        assertTrue(call.get("ok").getAsBoolean());

        JsonObject read = session.read(SKILL, new JsonObject()).get(2, TimeUnit.SECONDS);
        assertEquals("skill body", read.get("text").getAsString());

        AtomicInteger changes = new AtomicInteger();
        Runnable unsubscribe = session.onChange(change -> changes.incrementAndGet());
        try {
            CapabilityCatalog.register(new CapabilityDescriptor(CapabilityId.of("test", "session.extra"),
                            CapabilityKind.RESOURCE, CapabilityBinding.LOCAL, "extra", ToolSide.CLIENT,
                            ToolPermission.EVERYONE, "test", new JsonObject()),
                    (context, args) -> CompletableFuture.completedFuture(new JsonObject()));
            assertEquals(0, changes.get(), "private changes stay with their publisher");
        } finally {
            unsubscribe.run();
        }
    }

    @Test
    void discoveryPreservesSubSecondLimits() {
        assertToolWait(750L, 1L, false);
    }

    @Test
    void discoveryNeverShortensALongActionWhenDisplayingSeconds() {
        assertToolWait(70_001L, 71L, true);
    }

    @Test
    void aWorkflowAdvertisesItsCallLimitAlongsideAtomicTools() {
        AgentSession session = AgentSession.server(ToolCaller.agent(false));
        WorkflowDeclaration plan = new WorkflowDeclaration(CapabilityId.parse(TOOL.toString()), "Gather",
                List.of(WorkflowStep.of("scan", "test:scan")), 40, false);
        Runnable remove = WorkflowInstaller.install(plan, session.caller().id(), ToolSide.SERVER, ToolPermission.EVERYONE);
        try {
            ToolPolicy policy = CapabilityCatalog.registeredTool(TOOL).tool().policy();
            assertWaitPolicy(session, policy.timeoutMillis(), TimeUnit.MILLISECONDS.toSeconds(policy.timeoutMillis()), true);
        } finally {
            remove.run();
        }
    }

    @Test
    void workflowWaitTracksLateDependenciesAcrossAllDiscoveryPaths() {
        AgentSession session = AgentSession.server(ToolCaller.agent(false));
        var actionId = ToolId.of("test", "mine");
        var action = new SessionTool(actionId, ToolPolicy.forCategory(ToolCategory.SERVER_READ).withTimeout(70_001L));
        WorkflowDeclaration plan = new WorkflowDeclaration(CapabilityId.parse(TOOL.toString()), "Gather",
                List.of(WorkflowStep.of(actionId.toString()).costing(5)), 5, false);
        Runnable remove = WorkflowInstaller.install(plan, session.caller().id(), ToolSide.SERVER, ToolPermission.EVERYONE);
        List<Long> updates = new ArrayList<>();
        Runnable unsubscribe = session.onChange(change -> {
            if (change.action() == CapabilityChange.Action.UPDATED && change.descriptor().id().equals(plan.id())) {
                updates.add(change.descriptor().attributes().get("timeoutMillis").getAsLong());
            }
        });
        try {
            var initial = CapabilityCatalog.find(plan.id()).orElseThrow();
            long before = initial.attributes().get("timeoutMillis").getAsLong();
            TianshuTools.register(action, session.caller().id(), CapabilitySharing.NONE);
            long after = CapabilityCatalog.registeredTool(TOOL).tool().policy().timeoutMillis();
            assertTrue(after > action.policy().timeoutMillis());
            assertWaitPolicy(session, after, TimeUnit.MILLISECONDS.toSeconds(after), true);
            assertEquals(before, initial.attributes().get("timeoutMillis").getAsLong());
            assertEquals(after, CapabilityCatalog.find(plan.id()).orElseThrow().attributes().get("timeoutMillis").getAsLong());

            TianshuTools.unregister(action);
            assertWaitPolicy(session, before, TimeUnit.MILLISECONDS.toSeconds(before), true);
            assertEquals(List.of(after, before), updates);
        } finally {
            unsubscribe.run();
            TianshuTools.unregister(action);
            remove.run();
        }
    }

    private static void assertToolWait(long millis, long seconds, boolean cancelable) {
        TianshuTools.registerBuiltin(new SessionTool(
                ToolPolicy.forCategory(ToolCategory.LOCAL).withTimeout(millis).withCancelable(cancelable)));
        CapabilitySubscriptions.declare("tianshu", CapabilitySubscription.everythingFrom("test"));
        assertWaitPolicy(AgentSession.client(ToolCaller.agent(false)), millis, seconds, cancelable);
    }

    private static void assertWaitPolicy(AgentSession session, long millis, long seconds, boolean cancelable) {
        ToolSpec tool = session.tools().stream().filter(spec -> spec.id().equals(TOOL)).findFirst().orElseThrow();
        assertEquals(millis, tool.timeoutMillis());
        assertEquals(cancelable, tool.cancelable());

        JsonObject document = session.describe();
        for (String section : List.of("tools", "capabilities")) {
            JsonObject row = document.getAsJsonArray(section).asList().stream()
                    .map(JsonElement::getAsJsonObject)
                    .filter(entry -> TOOL.toString().equals(entry.get("id").getAsString()))
                    .findFirst().orElseThrow();
            assertEquals(millis, row.get("timeoutMillis").getAsLong());
            assertEquals(cancelable, row.get("cancelable").getAsBoolean());
            if (section.equals("capabilities")) {
                assertEquals(seconds, row.get("waitLimitSeconds").getAsLong());
            }
        }
    }

    private record SessionTool(ToolId id, ToolPolicy policy) implements TianshuTool<JsonObject, JsonObject> {

        private SessionTool(ToolPolicy policy) {
            this(TOOL, policy);
        }

        @Override
        public ToolCategory category() {
            return ToolCategory.LOCAL;
        }

        @Override
        public String description() {
            return "Agent session test tool.";
        }

        @Override
        public Type argsType() {
            return JsonObject.class;
        }

        @Override
        public Type resultType() {
            return JsonObject.class;
        }

        @Override
        public CompletableFuture<JsonObject> invoke(ToolContext context, JsonObject args) {
            JsonObject result = new JsonObject();
            result.addProperty("value", "ok");
            return CompletableFuture.completedFuture(result);
        }
    }

    /** A row from a module, opened to everyone: the provider half of the sharing declaration. */
    private static com.google.gson.JsonObject shared() {
        com.google.gson.JsonObject attributes = new com.google.gson.JsonObject();
        attributes.addProperty("share", "all");
        return attributes;
    }
}
