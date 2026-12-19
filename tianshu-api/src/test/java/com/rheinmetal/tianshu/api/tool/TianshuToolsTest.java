package com.rheinmetal.tianshu.api.tool;

import com.rheinmetal.tianshu.api.capability.CapabilitySharing;
import com.rheinmetal.tianshu.api.capability.CapabilitySubscription;
import com.rheinmetal.tianshu.api.capability.CapabilitySubscriptions;
import org.junit.jupiter.api.BeforeEach;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.rheinmetal.tianshu.api.capability.CapabilityBinding;
import com.rheinmetal.tianshu.api.capability.CapabilityCatalog;
import com.rheinmetal.tianshu.api.capability.CapabilityDescriptor;
import com.rheinmetal.tianshu.api.capability.CapabilityId;
import com.rheinmetal.tianshu.api.capability.CapabilityKind;
import com.rheinmetal.tianshu.api.capability.WorkflowDeclaration;
import com.rheinmetal.tianshu.api.capability.WorkflowInstaller;
import com.rheinmetal.tianshu.api.capability.WorkflowStep;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Type;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TianshuToolsTest {

    @BeforeEach
    void subscribeToFixtures() {
        CapabilitySubscriptions.declare("anothermod", CapabilitySubscription.atomicFrom(CapabilitySharing.BASE_PROVIDER));
    }

    @AfterEach
    void withdrawSubscriptions() {
        CapabilitySubscriptions.withdraw("anothermod");
    }


    private static final ToolId ECHO = ToolId.of("test", "echo");

    @AfterEach
    void cleanRegistry() {
        TianshuTools.unregister(ECHO);
        TianshuTools.unregister(ToolId.of("test", "write"));
        TianshuTools.unregister(ToolId.of("test", "read"));
        TianshuTools.unregister(ToolId.of("test", "slow"));
        TianshuTools.unregister(ToolId.of("test", "operator"));
        TianshuTools.uninstallServerChannel();
    }


    @Test
    void aPlayerCallingInARapidLoopIsThrottledButTheAgentIsNot() throws Exception {
        TianshuTools.registerBuiltin(new EchoTool());
        TianshuTools.clearRateLimits();
        JsonObject args = JsonParser.parseString("{\"text\":\"hi\",\"count\":1}").getAsJsonObject();

        int limited = 0;
        for (int call = 0; call < 40; call++) {
            JsonObject envelope = TianshuTools.callJson(ECHO, args, ToolCaller.player("p1", false))
                    .get(2, TimeUnit.SECONDS);
            if (!envelope.get("ok").getAsBoolean()) {
                assertEquals("RATE_LIMITED", envelope.get("code").getAsString());
                limited++;
            }
        }
        assertTrue(limited > 0, "a player hammering one tool must eventually be throttled");

        for (int call = 0; call < 40; call++) {
            JsonObject envelope = TianshuTools.callJson(ECHO, args, ToolCaller.agent(false))
                    .get(2, TimeUnit.SECONDS);
            assertTrue(envelope.get("ok").getAsBoolean(), "the agent is a trusted peer, not a network surface");
        }
    }

    @Test
    void aLocalToolWorksForAnyCallerAndBothPaths() throws Exception {
        TianshuTools.registerBuiltin(new EchoTool());

        ToolHandle<Query, Answer> echo = TianshuTools.handle(ECHO, Query.class, Answer.class);
        Answer typed = echo.call(new Query("hello", 2), ToolCaller.mod("anothermod"))
                .get(2, TimeUnit.SECONDS);
        assertEquals("hello", typed.text);

        JsonObject envelope = TianshuTools.callJson(ECHO,
                        JsonParser.parseString("{\"text\":\"hello\",\"count\":2}"),
                        ToolCaller.agent(false))
                .get(2, TimeUnit.SECONDS);
        assertTrue(envelope.get("ok").getAsBoolean());
        assertEquals("hello", envelope.getAsJsonObject("result").get("text").getAsString());
    }

    @Test
    void envelopesCarryTimingAndPayloadSize() throws Exception {
        TianshuTools.registerBuiltin(new EchoTool());
        JsonObject success = TianshuTools.callJson(ECHO,
                        JsonParser.parseString("{\"text\":\"hello\"}"), ToolCaller.agent(false))
                .get(2, TimeUnit.SECONDS);
        assertTrue(success.get("durationMs").getAsLong() >= 0);
        assertTrue(success.get("bytes").getAsInt() > 0);

        JsonObject failure = TianshuTools.callJson(ToolId.of("test", "missing"), new JsonObject(),
                ToolCaller.agent(false)).get(2, TimeUnit.SECONDS);
        assertTrue(failure.get("durationMs").getAsLong() >= 0);
        assertFalse(failure.has("bytes"));
    }

    @Test
    void theTierDecidesThePolicyNotTheCategory() {
        // Survival-tier work is what a player does by hand, so it needs no switch and no operator. Only a tool that
        // reaches for FULL is a power an operator hands over; the category only says which tier a tool starts at.
        assertTrue(ToolPolicy.forTier(ToolAutonomy.READ_ONLY).enabledByDefault());
        assertTrue(ToolPolicy.forTier(ToolAutonomy.CONSERVATIVE).enabledByDefault());
        assertFalse(ToolPolicy.forTier(ToolAutonomy.FULL).enabledByDefault());
        assertEquals(ToolPermission.EVERYONE, ToolPolicy.forTier(ToolAutonomy.CONSERVATIVE).permission());
        assertEquals(ToolPermission.OPERATOR, ToolPolicy.forTier(ToolAutonomy.FULL).permission());
        // A world change is survival-tier, so a plain SERVER_WRITE tool is on: that is the difference between "another
        // mod may craft" and "another mod may teleport".
        assertTrue(ToolPolicy.forCategory(ToolCategory.SERVER_WRITE).enabledByDefault());
        assertEquals(ToolPermission.EVERYONE, ToolPolicy.forCategory(ToolCategory.SERVER_WRITE).permission());
    }

    /**
     * A module's own entity is not a server policy: the base must not make it ask permission to walk.
     *
     * <p>Who may drive a body is settled per call by ownership, and what a body can do is settled by the capabilities
     * the module registered it with. A default-off switch here would be the base owning someone else's mod.</p>
     */
    @Test
    void aBodyToolIsOfferedWithoutBeingSwitchedOn() {
        assertTrue(ToolPolicy.forCategory(ToolCategory.BODY_WRITE).enabledByDefault());
        assertEquals(ToolPermission.EVERYONE, ToolPolicy.forCategory(ToolCategory.BODY_WRITE).permission());
    }

    @Test
    void aSurvivalWriteRunsWithoutASwitchOrAnOperator() throws Exception {
        // A world change at the survival tier is what the player does by hand: another mod may craft or move items
        // without anyone opening a switch first.
        ToolId write = ToolId.of("test", "write");
        TianshuTools.registerBuiltin(new FixedResultTool(write, ToolCategory.SERVER_WRITE, "changed"));
        ToolHandle<Query, Answer> handle = TianshuTools.handle(write, Query.class, Answer.class);
        try {
            Answer answer = handle.call(new Query("x", 1), ToolCaller.player("p1", false), ToolSide.SERVER)
                    .get(2, TimeUnit.SECONDS);
            assertEquals("changed", answer.text);
        } finally {
            TianshuTools.unregister(write);
        }
    }

    @Test
    void aFullTierWriteStartsDisabledAndNeedsAnOperator() throws Exception {
        ToolId write = ToolId.of("test", "full-write");
        TianshuTools.registerBuiltin(new FixedResultTool(write, ToolCategory.SERVER_WRITE, ToolAutonomy.FULL,
                "changed"));
        ToolHandle<Query, Answer> handle = TianshuTools.handle(write, Query.class, Answer.class);
        try {
            ExecutionException disabled = assertThrows(ExecutionException.class,
                    () -> handle.call(new Query("x", 1), ToolCaller.player("p1", true), ToolSide.SERVER)
                            .get(2, TimeUnit.SECONDS));
            assertInstanceOf(ToolException.class, disabled.getCause());
            assertEquals(ToolError.DISABLED, ((ToolException) disabled.getCause()).code());

            TianshuTools.setEnabled(write, true);
            ExecutionException noPermission = assertThrows(ExecutionException.class,
                    () -> handle.call(new Query("x", 1), ToolCaller.player("p1", false), ToolSide.SERVER)
                            .get(2, TimeUnit.SECONDS));
            assertEquals(ToolError.NO_PERMISSION, ((ToolException) noPermission.getCause()).code());

            Answer answer = handle.call(new Query("x", 1), ToolCaller.player("p1", true), ToolSide.SERVER)
                    .get(2, TimeUnit.SECONDS);
            assertEquals("changed", answer.text);
        } finally {
            TianshuTools.unregister(write);
        }
    }

    @Test
    void aServerToolWithoutADeclaredChannelIsUnavailable() throws Exception {
        ToolId read = ToolId.of("test", "read");
        TianshuTools.registerBuiltin(new FixedResultTool(read, ToolCategory.SERVER_READ, "server"));
        ToolHandle<Query, Answer> handle = TianshuTools.handle(read, Query.class, Answer.class);
        try {
            List<ToolSpec> catalogue = TianshuTools.catalog(ToolCaller.agent(false));
            assertTrue(catalogue.stream().noneMatch(spec -> spec.id().equals(read)));

            ExecutionException unsupported = assertThrows(ExecutionException.class,
                    () -> handle.call(new Query("x", 1), ToolCaller.agent(false), ToolSide.CLIENT)
                            .get(2, TimeUnit.SECONDS));
            assertEquals(ToolError.UNSUPPORTED_SIDE, ((ToolException) unsupported.getCause()).code());

            JsonObject envelope = TianshuTools.callJson(read, new JsonObject(), ToolCaller.agent(false),
                    ToolSide.CLIENT).get(2, TimeUnit.SECONDS);
            assertFalse(envelope.get("ok").getAsBoolean());
            assertEquals("UNSUPPORTED_SIDE", envelope.get("code").getAsString());
        } finally {
            TianshuTools.unregister(read);
        }
    }

    @Test
    void aServerToolOnTheClientTravelsOverTheInstalledChannel() throws Exception {
        ToolId read = ToolId.of("test", "read");
        TianshuTools.registerBuiltin(new FixedResultTool(read, ToolCategory.SERVER_READ, "client"));
        ToolHandle<Query, Answer> handle = TianshuTools.handle(read, Query.class, Answer.class);
        try {
            TianshuTools.installServerChannel((id, args, caller, timeoutMillis) -> {
                JsonObject result = new JsonObject();
                result.addProperty("text", "from-server:" + args.getAsJsonObject().get("text").getAsString());
                result.addProperty("count", 7);
                return CompletableFuture.completedFuture(result);
            });

            Answer typed = handle.call(new Query("ping", 1), ToolCaller.mod("anothermod"))
                    .get(2, TimeUnit.SECONDS);
            assertEquals("from-server:ping", typed.text);
            assertEquals(7, typed.count);
        } finally {
            TianshuTools.unregister(read);
        }
    }

    @Test
    void unknownToolsFailWithAStableCode() {
        ToolHandle<Query, Answer> missing = TianshuTools.handle(ToolId.of("test", "missing"), Query.class,
                Answer.class);
        ExecutionException failure = assertThrows(ExecutionException.class,
                () -> missing.call(new Query("x", 1), ToolCaller.agent(false)).get(2, TimeUnit.SECONDS));
        assertEquals(ToolError.UNKNOWN_TOOL, ((ToolException) failure.getCause()).code());
    }

    @Test
    void malformedArgumentsBecomeInvalidArgsRatherThanAnException() throws Exception {
        TianshuTools.registerBuiltin(new EchoTool());
        JsonObject envelope = TianshuTools.callJson(ECHO, JsonParser.parseString("{\"text\":123,\"count\":\"x\"}"),
                ToolCaller.agent(false)).get(2, TimeUnit.SECONDS);
        var handled = TianshuTools.callHandled(ECHO, JsonParser.parseString("{\"count\":\"x\"}"),
                ToolCaller.agent(false), ToolSide.CLIENT);
        assertEquals("INVALID_ARGS", handled.result().join().get("code").getAsString());
        assertFalse(envelope.get("ok").getAsBoolean());
        assertEquals("INVALID_ARGS", envelope.get("code").getAsString());
    }

    @Test
    void aCancelledLocalInvocationIsRefusedBeforeItStarts() {
        TianshuTools.registerBuiltin(new EchoTool());
        var args = JsonParser.parseString("{\"text\":\"ping\",\"count\":1}");
        var reply = TianshuTools.callJson(ECHO, args, ToolCaller.agent(false), ToolSide.CLIENT, () -> true).join();
        assertEquals("CANCELLED", reply.get("code").getAsString());
        assertFalse(TianshuTools.isUnconfirmed(reply));
    }

    @Test
    void aLocalStopWaitsForTheProvidersReceipt() {
        var provider = new SlowTool(ToolPolicy.forCategory(ToolCategory.LOCAL).withCancelable(true));
        TianshuTools.registerBuiltin(provider);
        var handle = TianshuTools.callHandled(provider.id(), new JsonObject(), ToolCaller.agent(false), ToolSide.CLIENT);
        assertTrue(handle.requestId().isEmpty());
        assertTrue(handle.requestStop());
        assertTrue(provider.signal.isCancelled());
        assertEquals(StopRequestStatus.ALREADY_REQUESTED, handle.requestStopStatus());
        assertFalse(handle.requestStop());
        assertFalse(handle.cancel());
        assertFalse(handle.result().isDone());
        assertTrue(provider.result.completeExceptionally(new ToolException(ToolError.CANCELLED, "stopped")));
        var receipt = handle.result().join();
        assertEquals("CANCELLED", receipt.get("code").getAsString());
        assertFalse(TianshuTools.isUnconfirmed(receipt));
        assertEquals(StopRequestStatus.ALREADY_FINISHED, handle.requestStopStatus());
        assertFalse(handle.requestStop());
        assertFalse(handle.cancel());
    }

    @Test
    void aLocalActionMayFinishSuccessfullyAfterAStopRequest() {
        var provider = new SlowTool(ToolPolicy.forCategory(ToolCategory.LOCAL).withCancelable(true));
        TianshuTools.registerBuiltin(provider);
        var handle = TianshuTools.callHandled(provider.id(), new JsonObject(), ToolCaller.agent(false), ToolSide.SERVER);
        assertEquals(StopRequestStatus.ACCEPTED, handle.requestStopStatus());
        assertTrue(provider.result.complete(new Answer("finished", 1)));
        assertEquals("finished", handle.result().join().getAsJsonObject("result").get("text").getAsString());
        assertEquals(StopRequestStatus.ALREADY_FINISHED, handle.requestStopStatus());
    }

    @Test
    void aLocalToolThatCannotStopKeepsRunning() {
        var provider = new SlowTool(ToolPolicy.forCategory(ToolCategory.LOCAL));
        TianshuTools.registerBuiltin(provider);
        var handle = TianshuTools.callHandled(provider.id(), new JsonObject(), ToolCaller.agent(false), ToolSide.CLIENT);
        assertFalse(handle.requestStop());
        assertEquals(StopRequestStatus.UNSUPPORTED, handle.requestStopStatus());
        assertFalse(handle.cancel());
        assertFalse(provider.signal.isCancelled());
        assertTrue(provider.result.complete(new Answer("finished", 1)));
        assertTrue(handle.result().join().get("ok").getAsBoolean());
        assertEquals(StopRequestStatus.ALREADY_FINISHED, handle.requestStopStatus());
    }

    @Test
    void aLocalWorkflowStopsItsActiveNodeAndSkipsTheNextOne() {
        CapabilitySubscriptions.declare("anothermod",
                CapabilitySubscription.everythingFrom(CapabilitySharing.BASE_PROVIDER));
        var provider = new SlowTool(ToolPolicy.forCategory(ToolCategory.LOCAL).withCancelable(true));
        TianshuTools.registerBuiltin(provider);
        var caller = ToolCaller.mod("anothermod");
        var first = WorkflowStep.of("first", provider.id().toString());
        var second = WorkflowStep.of("second", provider.id().toString());
        var plan = new WorkflowDeclaration(CapabilityId.parse("test:chain"), "run twice",
                List.of(first, second), 1, false);
        Runnable remove = WorkflowInstaller.install(plan, CapabilitySharing.BASE_PROVIDER, ToolSide.SERVER,
                ToolPermission.EVERYONE, CapabilitySharing.ALL);
        try {
            var handle = TianshuTools.callHandled(ToolId.parse(plan.id().toString()), new JsonObject(), caller,
                    ToolSide.SERVER);
            assertTrue(handle.cancel());
            assertTrue(provider.signal.isCancelled());
            assertFalse(handle.result().isDone());
            assertTrue(provider.result.complete(new Answer("finished", 1)));
            var receipt = handle.result().join();
            assertEquals("CANCELLED", receipt.get("code").getAsString());
            assertFalse(TianshuTools.isUnconfirmed(receipt));
            assertEquals(1, provider.calls);
        } finally {
            remove.run();
        }
    }

    @Test
    void aHandledCallIsBoundedEvenWhenTheChannelDoesNotTimeItOut() throws Exception {
        ToolId read = ToolId.of("test", "read");
        TianshuTools.registerBuiltin(new FixedResultTool(read, ToolCategory.SERVER_READ, "unused",
                ToolPolicy.forCategory(ToolCategory.SERVER_READ).withTimeout(100)));
        TianshuTools.installServerChannel((id, args, caller, timeout) -> new CompletableFuture<>());
        var args = JsonParser.parseString("{\"text\":\"ping\",\"count\":1}");
        var handle = TianshuTools.callHandled(read, args, ToolCaller.agent(false), ToolSide.CLIENT);
        var failure = handle.result().get(2, TimeUnit.SECONDS);
        assertEquals("TIMEOUT", failure.get("code").getAsString());
        assertTrue(TianshuTools.isUnconfirmed(failure));
        assertEquals(handle.requestId(), failure.get("requestId").getAsString());
    }

    @Test
    void aWaitTimeoutLeavesTheProviderFreeToFinish() {
        var provider = new SlowTool(ToolPolicy.forCategory(ToolCategory.LOCAL).withTimeout(100));
        ToolId slow = provider.id();
        TianshuTools.registerBuiltin(provider);
        ToolHandle<Query, Answer> handle = TianshuTools.handle(slow, Query.class, Answer.class);
        try {
            ExecutionException failure = assertThrows(ExecutionException.class,
                    () -> handle.call(new Query("x", 1), ToolCaller.agent(false)).get(2, TimeUnit.SECONDS));
            ToolException timeout = assertInstanceOf(ToolException.class, failure.getCause());
            assertEquals(ToolError.TIMEOUT, timeout.code());
            assertTrue(timeout.unconfirmed());
            assertTrue(provider.result.complete(new Answer("late", 1)));
        } finally {
            TianshuTools.unregister(slow);
        }
    }

    @Test
    void duplicateRegistrationIsRejected() {
        TianshuTools.registerBuiltin(new EchoTool());
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> TianshuTools.registerBuiltin(new EchoTool()));
        assertTrue(failure.getMessage().contains(ECHO.toString()));
    }

    @Test
    void aCapabilityConflictDoesNotLeaveAToolRegisteredOrRemoveTheExistingCapability() {
        ToolId conflictedId = ToolId.of("test", "resource-conflict");
        CapabilityId capabilityId = CapabilityId.parse(conflictedId.toString());
        CapabilityDescriptor resource = new CapabilityDescriptor(capabilityId, CapabilityKind.RESOURCE,
                CapabilityBinding.LOCAL, "test resource", ToolSide.CLIENT, ToolPermission.EVERYONE,
                "test-provider", new JsonObject());
        CapabilityCatalog.register(resource, (context, args) -> CompletableFuture.completedFuture(new JsonObject()));

        try {
            IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                    () -> TianshuTools.registerBuiltin(new FixedResultTool(conflictedId, ToolCategory.LOCAL, "x")));
            assertTrue(failure.getMessage().contains("already registered"));

            assertFalse(TianshuTools.catalog(ToolCaller.agent(false), ToolSide.CLIENT).stream()
                    .anyMatch(spec -> spec.id().equals(conflictedId)));
            assertEquals(resource, CapabilityCatalog.find(capabilityId).orElseThrow());

            TianshuTools.unregister(conflictedId);
            assertEquals(resource, CapabilityCatalog.find(capabilityId).orElseThrow());
        } finally {
            CapabilityCatalog.unregister(capabilityId);
        }
    }

    @Test
    void theCatalogueListsDisabledToolsButHidesOnesTheCallerMayNeverUse() {
        ToolId operatorOnly = ToolId.of("test", "operator");
        TianshuTools.registerBuiltin(new EchoTool());
        TianshuTools.registerBuiltin(new FixedResultTool(operatorOnly, ToolCategory.SERVER_READ, "x",
                ToolPolicy.forCategory(ToolCategory.SERVER_READ)
                        .withPermission(ToolPermission.OPERATOR)
                        .withTimeout(500)));
        TianshuTools.setEnabled(ECHO, false);
        try {
            List<ToolSpec> plain = TianshuTools.catalog(ToolCaller.agent(false), ToolSide.SERVER);
            assertTrue(plain.stream().anyMatch(spec -> spec.id().equals(ECHO) && !spec.enabled()));
            assertTrue(plain.stream().noneMatch(spec -> spec.id().equals(operatorOnly)));

            List<ToolSpec> operator = TianshuTools.catalog(ToolCaller.player("op", true), ToolSide.SERVER);
            assertTrue(operator.stream().anyMatch(spec -> spec.id().equals(operatorOnly)));
        } finally {
            TianshuTools.unregister(operatorOnly);
            TianshuTools.clearEnabledOverride(ECHO);
        }
    }

    public static final class Query {
        public String text;
        public int count;

        public Query(String text, int count) {
            this.text = text;
            this.count = count;
        }
    }

    public static final class Answer {
        public String text;
        public int count;

        public Answer(String text, int count) {
            this.text = text;
            this.count = count;
        }
    }

    private static final class EchoTool implements TianshuTool<Query, Answer> {
        @Override
        public ToolId id() {
            return ECHO;
        }

        @Override
        public ToolCategory category() {
            return ToolCategory.LOCAL;
        }

        @Override
        public String description() {
            return "Echoes its argument; a test double.";
        }

        @Override
        public Type argsType() {
            return Query.class;
        }

        @Override
        public Type resultType() {
            return Answer.class;
        }

        @Override
        public CompletableFuture<Answer> invoke(ToolContext context, Query args) {
            return CompletableFuture.completedFuture(new Answer(args.text, args.count));
        }
    }

    private static final class FixedResultTool implements TianshuTool<Query, Answer> {
        private final ToolId id;
        private final ToolCategory category;
        private final ToolAutonomy autonomy;
        private final String text;
        private final ToolPolicy policy;

        FixedResultTool(ToolId id, ToolCategory category, String text) {
            this(id, category, null, text, null);
        }

        FixedResultTool(ToolId id, ToolCategory category, ToolAutonomy autonomy, String text) {
            this(id, category, autonomy, text, null);
        }

        FixedResultTool(ToolId id, ToolCategory category, String text, ToolPolicy policy) {
            this(id, category, null, text, policy);
        }

        FixedResultTool(ToolId id, ToolCategory category, ToolAutonomy autonomy, String text, ToolPolicy policy) {
            this.id = id;
            this.category = category;
            this.autonomy = autonomy;
            this.text = text;
            this.policy = policy;
        }

        @Override
        public ToolId id() {
            return id;
        }

        @Override
        public ToolCategory category() {
            return category;
        }

        @Override
        public String description() {
            return "Returns a fixed answer; a test double.";
        }

        @Override
        public Type argsType() {
            return Query.class;
        }

        @Override
        public Type resultType() {
            return Answer.class;
        }

        @Override
        public AutonomyRequirement requiredAutonomy() {
            return autonomy == null ? category.defaultAutonomy() : autonomy;
        }

        @Override
        public ToolPolicy policy() {
            return policy == null ? ToolPolicy.forTier(requiredAutonomy()) : policy;
        }

        @Override
        public CompletableFuture<Answer> invoke(ToolContext context, Query args) {
            return CompletableFuture.completedFuture(new Answer(text, 1));
        }
    }

    private static final class SlowTool implements TianshuTool<Query, Answer> {
        private final ToolPolicy policy;
        private final CompletableFuture<Answer> result = new CompletableFuture<>();
        private CancellationSignal signal;
        private int calls;

        SlowTool(ToolPolicy policy) {
            this.policy = policy;
        }

        @Override
        public ToolId id() {
            return ToolId.of("test", "slow");
        }

        @Override
        public ToolCategory category() {
            return ToolCategory.LOCAL;
        }

        @Override
        public String description() {
            return "Waits for a test-controlled result.";
        }

        @Override
        public Type argsType() {
            return Query.class;
        }

        @Override
        public Type resultType() {
            return Answer.class;
        }

        @Override
        public ToolPolicy policy() {
            return policy;
        }

        @Override
        public CompletableFuture<Answer> invoke(ToolContext context, Query args) {
            signal = context.cancellation();
            calls++;
            return result;
        }
    }
}
