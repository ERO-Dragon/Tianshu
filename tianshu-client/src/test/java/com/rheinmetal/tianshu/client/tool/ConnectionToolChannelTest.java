package com.rheinmetal.tianshu.client.tool;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.rheinmetal.tianshu.api.assembly.TianshuRuntimePorts;
import com.rheinmetal.tianshu.api.assembly.TickSignals;
import com.rheinmetal.tianshu.api.tool.CancellationToken;
import com.rheinmetal.tianshu.api.agent.AgentSession;
import com.rheinmetal.tianshu.api.tool.TianshuTool;
import com.rheinmetal.tianshu.api.tool.TianshuTools;
import com.rheinmetal.tianshu.api.tool.ToolCallHandle;
import com.rheinmetal.tianshu.api.tool.ReservedToolCalls;
import com.rheinmetal.tianshu.api.tool.StopRequestStatus;
import com.rheinmetal.tianshu.api.tool.ToolCaller;
import com.rheinmetal.tianshu.api.tool.ToolCategory;
import com.rheinmetal.tianshu.api.tool.ToolContext;
import com.rheinmetal.tianshu.api.tool.ToolCatalogEntry;
import com.rheinmetal.tianshu.api.tool.ToolError;
import com.rheinmetal.tianshu.api.tool.ToolException;
import com.rheinmetal.tianshu.api.tool.ToolId;
import com.rheinmetal.tianshu.api.tool.ToolPolicy;
import com.rheinmetal.tianshu.api.tool.ToolSide;
import com.rheinmetal.tianshu.api.tool.ToolTransport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConnectionToolChannelTest {

    private static final ToolId REMOTE = ToolId.of("test", "remote");
    private static final ToolId OPERATOR_ONLY = ToolId.of("test", "operator-remote");
    private static final ToolId DECLARED = ToolId.of("test", "declared");

    private final AtomicReference<String> lastRequestId = new AtomicReference<>();
    private final AtomicReference<JsonElement> lastArgs = new AtomicReference<>();
    private final AtomicReference<ToolId> lastToolId = new AtomicReference<>();

    private final AtomicReference<ToolCaller> lastCaller = new AtomicReference<>();

    @BeforeEach
    void setUp() {
        TianshuTools.registerBuiltin(new RemoteTool(REMOTE, ToolCategory.SERVER_READ,
                ToolPolicy.forCategory(ToolCategory.SERVER_READ)));
        TianshuTools.registerBuiltin(new RemoteTool(OPERATOR_ONLY, ToolCategory.SERVER_READ,
                ToolPolicy.forCategory(ToolCategory.SERVER_READ)));
        TianshuRuntimePorts.register(ToolTransport.class, (requestId, id, args, caller, timeoutMillis) -> {
            lastRequestId.set(requestId);
            lastCaller.set(caller);
            lastToolId.set(id);
            lastArgs.set(args);
        });
        ConnectionToolChannel.install();
    }

    @AfterEach
    void clean() {
        ConnectionToolChannel.uninstall();
        TianshuTools.unregister(REMOTE);
        TianshuTools.unregister(OPERATOR_ONLY);
        ServerToolDeclarations.clearForTests();
        TianshuRuntimePorts.clear();
        TianshuTools.uninstallServerChannel();
    }

    @Test
    void aCallerChosenRequestIdIsStableOnRetryAndComesBackInTheEnvelope() throws Exception {
        // The server executes one (caller, requestId) pair once and replays the reply for a short window. That only
        // helps a retrying caller if it can present the same id and learn it — every attempt used to mint a fresh
        // uuid, so a timed-out write was genuinely performed twice when the model tried again.
        ToolCallHandle handle = TianshuTools.callHandled(REMOTE, JsonParser.parseString("{\"text\":\"hi\"}"),
                ToolCaller.agent(false), ToolSide.CLIENT, "retry-me-1");
        String wireId = lastRequestId.get();

        ConnectionToolChannel.complete(lastRequestId.get(), JsonParser.parseString("{\"reply\":\"world\"}"));

        JsonObject result = handle.result().get(2, TimeUnit.SECONDS);
        assertTrue(result.get("ok").getAsBoolean(), result.toString());
        assertEquals("retry-me-1", result.get("requestId").getAsString(),
                "the envelope carries the id so a caller that never saw an answer can retry with it");
        ToolCallHandle retry = TianshuTools.callHandled(REMOTE, new JsonObject(), ToolCaller.agent(false),
                ToolSide.CLIENT, handle.requestId());
        assertEquals(wireId, lastRequestId.get());
        assertFalse(handle.cancel());
        assertTrue(retry.cancel());
    }

    @Test
    void aCallWithoutAChosenIdStillMintsOne() throws Exception {
        ToolCallHandle handle = TianshuTools.callHandled(REMOTE, JsonParser.parseString("{}"),
                ToolCaller.agent(false), ToolSide.CLIENT);

        assertTrue(lastRequestId.get().startsWith("tool-"), lastRequestId.get());
        ConnectionToolChannel.complete(lastRequestId.get(), JsonParser.parseString("{\"reply\":\"ok\"}"));
        assertEquals(handle.requestId(), handle.result().get(2, TimeUnit.SECONDS).get("requestId").getAsString());
    }

    @Test
    void aCallTravelsOutAndCompletesWhenTheAnswerArrives() throws Exception {
        CompletableFuture<JsonObject> envelope = TianshuTools.callJson(REMOTE,
                JsonParser.parseString("{\"text\":\"hello\"}"), ToolCaller.agent(false), ToolSide.CLIENT);
        assertFalse(envelope.isDone(), "the call must wait for the server");

        ConnectionToolChannel.complete(lastRequestId.get(), JsonParser.parseString("{\"reply\":\"world\"}"));

        JsonObject result = envelope.get(2, TimeUnit.SECONDS);
        assertTrue(result.get("ok").getAsBoolean());
        assertEquals("world", result.getAsJsonObject("result").get("reply").getAsString());
        assertEquals("hello", lastArgs.get().getAsJsonObject().get("text").getAsString());
    }

    @Test
    void aServerBodyCannotCrossTheWireAsTheConnectedPlayer() throws Exception {
        var client = new ToolCallClient((requestId, toolId, args, module) -> lastRequestId.set(requestId));
        TianshuRuntimePorts.register(ToolTransport.class, client);
        client.receiveCatalog(List.of(new ToolCatalogEntry(REMOTE.toString(), true)));
        var body = ToolCaller.body("npc", ToolCaller.mod("owner"));

        var json = TianshuTools.callJson(REMOTE, new JsonObject(), body).get(2, TimeUnit.SECONDS);
        assertEquals("UNSUPPORTED_ACTOR", json.get("code").getAsString());
        var handled = TianshuTools.callHandled(REMOTE, new JsonObject(), body, ToolSide.CLIENT, "retry");
        var reply = handled.result().get(2, TimeUnit.SECONDS);
        assertEquals("UNSUPPORTED_ACTOR", reply.get("code").getAsString());
        assertEquals("retry", reply.get("requestId").getAsString());
        assertFalse(handled.cancel());

        var tool = TianshuTools.handle(REMOTE, Args.class, Answer.class);
        var failure = assertThrows(CompletionException.class, () -> tool.call(new Args(), body).join());
        assertEquals(ToolError.UNSUPPORTED_ACTOR, assertInstanceOf(ToolException.class, failure.getCause()).code());
        assertNull(lastRequestId.get());
        assertNotNull(tool.call(new Args(), body, ToolSide.SERVER).join());
    }

    @Test
    void oneCallerCannotFillTheWholePendingWindow() throws Exception {
        for (int index = 0; index < 8; index++) {
            TianshuTools.callJson(REMOTE, JsonParser.parseString("{}"), ToolCaller.agent(false));
        }
        JsonObject ninth = TianshuTools.callJson(REMOTE, JsonParser.parseString("{}"),
                ToolCaller.agent(false)).get(2, TimeUnit.SECONDS);

        assertFalse(ninth.get("ok").getAsBoolean());
        assertEquals("BUSY", ninth.get("code").getAsString());
    }

    @Test
    void aCatalogRefreshActivatesTheDeclarationsTheServerNames() throws Exception {
        ServerToolDeclarations.declareBuiltin(new RemoteTool(DECLARED, ToolCategory.SERVER_READ,
                ToolPolicy.forCategory(ToolCategory.SERVER_READ)));

        CompletableFuture<Void> refresh = ConnectionToolChannel.refreshCatalog();
        assertEquals(ReservedToolCalls.CATALOG, lastToolId.get());
        assertEquals(ToolCaller.Kind.PLAYER, lastCaller.get().kind());
        assertFalse(lastCaller.get().operator());
        ConnectionToolChannel.complete(lastRequestId.get(),
                JsonParser.parseString("{\"tools\":[{\"id\":\"test:declared\",\"enabled\":true}]}"));

        refresh.get(2, TimeUnit.SECONDS);
        assertEquals(DECLARED, TianshuTools.find(DECLARED).id());
    }

    @Test
    void remoteNpcCommandFollowsTheServerCatalogue() {
        var id = BodyCommandRunTool.ID;
        ServerToolDeclarations.declareBuiltin(new BodyCommandRunTool());
        var caller = ToolCaller.player("p", true);
        java.util.function.BooleanSupplier listed = () -> TianshuTools.catalog(caller, ToolSide.CLIENT)
                .stream().anyMatch(tool -> tool.id().equals(id));
        assertFalse(listed.getAsBoolean());
        ServerToolDeclarations.synchronize(java.util.List.of(new ToolCatalogEntry(id.toString(), true)));
        assertTrue(listed.getAsBoolean());
        ServerToolDeclarations.synchronize(java.util.List.of());
        assertFalse(listed.getAsBoolean());
    }

    @Test
    void aHandledCallCanBeCancelledAndTheServerIsNotified() throws Exception {
        ToolCallHandle handle = TianshuTools.callHandled(REMOTE, JsonParser.parseString("{}"),
                ToolCaller.agent(false), ToolSide.CLIENT);
        assertFalse(handle.requestStop());
        assertEquals(StopRequestStatus.UNSUPPORTED, handle.requestStopStatus());
        assertEquals(REMOTE, lastToolId.get());
        assertFalse(handle.result().isDone());
        assertTrue(handle.cancel());

        JsonObject envelope = handle.result().get(2, TimeUnit.SECONDS);
        assertEquals(StopRequestStatus.ALREADY_FINISHED, handle.requestStopStatus());
        assertFalse(envelope.get("ok").getAsBoolean());
        assertEquals("CANCELLED", envelope.get("code").getAsString());
        assertEquals(ToolId.of("minecraft", "tool.cancel"), lastToolId.get(),
                "the server must be told about the cancel");
    }

    @Test
    void sameIdFromTwoCallersRoutesEachReplyAndCancellationToItsOwner() {
        ToolCaller first = ToolCaller.player("one", false);
        ToolCaller second = ToolCaller.player("two", false);
        var args = new JsonObject();
        var one = TianshuTools.callHandled(REMOTE, args, first, ToolSide.CLIENT, "same");
        String firstWire = lastRequestId.get();
        assertFalse(AgentSession.client(second).cancel("same"));
        var two = TianshuTools.callHandled(REMOTE, args, second, ToolSide.CLIENT, "same");
        String secondWire = lastRequestId.get();
        assertTrue(one.cancel());
        assertEquals(first, lastCaller.get());
        assertEquals(firstWire, lastArgs.get().getAsJsonObject().get("requestId").getAsString());
        ConnectionToolChannel.complete(firstWire, new JsonObject());
        assertFalse(two.result().isDone());
        ConnectionToolChannel.complete(secondWire, args);
        assertTrue(two.result().join().get("ok").getAsBoolean());
    }

    @Test
    void aStopBelongsToOneAttemptAndKeepsTheWaitUntilDisconnect() throws Exception {
        ToolId id = ToolId.of("test", "stoppable");
        TianshuTools.registerBuiltin(new RemoteTool(id, ToolCategory.SERVER_READ,
                ToolPolicy.forCategory(ToolCategory.SERVER_READ).withCancelable(true)));
        try {
            var caller = ToolCaller.agent(false);
            var action = TianshuTools.callHandled(id, new JsonObject(), caller, ToolSide.CLIENT, "same");
            var duplicate = TianshuTools.callHandled(id, new JsonObject(), caller, ToolSide.CLIENT, "same");
            String wireId = lastRequestId.get();
            assertTrue(duplicate.requestStop());
            assertEquals(ReservedToolCalls.REQUEST_STOP, lastToolId.get());
            assertEquals(wireId, lastArgs.get().getAsJsonObject().get("requestId").getAsString());
            String control = lastRequestId.get();
            assertFalse(action.requestStop());
            assertEquals(StopRequestStatus.ALREADY_REQUESTED, action.requestStopStatus());
            assertEquals(control, lastRequestId.get());
            ConnectionToolChannel.complete(control, new JsonObject());
            assertFalse(action.result().isDone());
            assertFalse(duplicate.result().isDone());

            ConnectionToolChannel.abandonConnection("connection ended");
            var failure = action.result().get(2, TimeUnit.SECONDS);
            assertEquals("UNAVAILABLE", failure.get("code").getAsString());
            assertTrue(TianshuTools.isUnconfirmed(failure));
            assertEquals(StopRequestStatus.ALREADY_FINISHED, action.requestStopStatus());
            assertTrue(TianshuTools.isUnconfirmed(duplicate.result().get(2, TimeUnit.SECONDS)));
            var retry = TianshuTools.callHandled(id, new JsonObject(), caller, ToolSide.CLIENT, "same");
            assertFalse(action.requestStop());
            assertTrue(retry.requestStop());
        } finally {
            TianshuTools.unregister(id);
        }
    }

    @Test
    void concurrentHandlesShareOneAcceptedStopRequest() throws Exception {
        ToolId id = ToolId.of("test", "concurrent-stoppable");
        AtomicInteger stopRequests = new AtomicInteger();
        AtomicReference<String> actionWireId = new AtomicReference<>();
        TianshuRuntimePorts.register(ToolTransport.class, (requestId, toolId, args, caller, timeoutMillis) -> {
            if (toolId.equals(id)) {
                actionWireId.set(requestId);
            } else if (toolId.equals(ReservedToolCalls.REQUEST_STOP)) {
                stopRequests.incrementAndGet();
            }
        });
        TianshuTools.registerBuiltin(new RemoteTool(id, ToolCategory.SERVER_READ,
                ToolPolicy.forCategory(ToolCategory.SERVER_READ).withCancelable(true)));
        try {
            var caller = ToolCaller.agent(false);
            var first = TianshuTools.callHandled(id, new JsonObject(), caller, ToolSide.CLIENT, "shared-stop");
            var duplicate = TianshuTools.callHandled(id, new JsonObject(), caller, ToolSide.CLIENT, "shared-stop");
            var ready = new CountDownLatch(2);
            var start = new CountDownLatch(1);
            var firstStatus = CompletableFuture.supplyAsync(() -> requestAfter(start, ready, first));
            var duplicateStatus = CompletableFuture.supplyAsync(() -> requestAfter(start, ready, duplicate));

            assertTrue(ready.await(2, TimeUnit.SECONDS));
            start.countDown();
            var statuses = List.of(firstStatus.get(2, TimeUnit.SECONDS), duplicateStatus.get(2, TimeUnit.SECONDS));
            assertEquals(1L, statuses.stream().filter(status -> status == StopRequestStatus.ACCEPTED).count());
            assertEquals(1L, statuses.stream().filter(status -> status == StopRequestStatus.ALREADY_REQUESTED).count());
            assertEquals(1, stopRequests.get());

            ConnectionToolChannel.complete(actionWireId.get(), new JsonObject());
            assertEquals(StopRequestStatus.ALREADY_FINISHED, first.requestStopStatus());
            assertEquals(StopRequestStatus.ALREADY_FINISHED, duplicate.requestStopStatus());
        } finally {
            TianshuTools.unregister(id);
        }
    }

    @Test
    void timeoutDoesNotSendASecondStopAfterOneWasAccepted() throws Exception {
        ToolId id = ToolId.of("test", "stop-then-timeout");
        AtomicInteger stopRequests = new AtomicInteger();
        TianshuRuntimePorts.register(ToolTransport.class, (requestId, toolId, args, caller, timeoutMillis) -> {
            if (toolId.equals(ReservedToolCalls.REQUEST_STOP)) {
                stopRequests.incrementAndGet();
            }
        });
        TianshuTools.registerBuiltin(new RemoteTool(id, ToolCategory.SERVER_READ,
                ToolPolicy.forCategory(ToolCategory.SERVER_READ).withCancelable(true).withTimeout(500)));
        try {
            var handle = TianshuTools.callHandled(id, new JsonObject(), ToolCaller.agent(false), ToolSide.CLIENT);
            assertEquals(StopRequestStatus.ACCEPTED, handle.requestStopStatus());
            assertEquals(1, stopRequests.get());

            JsonObject result = handle.result().get(2, TimeUnit.SECONDS);
            assertEquals("TIMEOUT", result.get("code").getAsString());
            assertEquals(1, stopRequests.get());
            assertEquals(StopRequestStatus.ALREADY_FINISHED, handle.requestStopStatus());
        } finally {
            TianshuTools.unregister(id);
        }
    }

    private static StopRequestStatus requestAfter(CountDownLatch start, CountDownLatch ready,
                                                   ToolCallHandle handle) {
        ready.countDown();
        try {
            if (!start.await(2, TimeUnit.SECONDS)) {
                throw new IllegalStateException("stop-request race did not start");
            }
            return handle.requestStopStatus();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("stop-request race was interrupted", interrupted);
        }
    }

    @Test
    void aWorkflowStopWaitsForTheOriginalServerReceipt() throws Exception {
        var stop = new CancellationToken();
        var caller = ToolCaller.agent(false);
        var reply = TianshuTools.callJson(REMOTE, new JsonObject(), caller, ToolSide.CLIENT, stop);
        String action = lastRequestId.get();
        stop.cancel();
        TickSignals.publish(TickSignals.TICK, 1);
        assertEquals(ReservedToolCalls.REQUEST_STOP, lastToolId.get());
        assertEquals(action, lastArgs.get().getAsJsonObject().get("requestId").getAsString());
        String control = lastRequestId.get();
        TickSignals.publish(TickSignals.TICK, 2);
        assertEquals(control, lastRequestId.get());
        ConnectionToolChannel.complete(control, new JsonObject());
        assertFalse(reply.isDone());
        var client = new ToolCallClient((id, tool, args, module) -> {});
        client.receiveResult(action, false, """
                {"subject":"BODY","outcome":"FAILED","detail":"path blocked","body":{"id":"worker","health":7}}
                """, "FAILED", "path blocked");
        var envelope = reply.get(2, TimeUnit.SECONDS);
        assertFalse(envelope.get("ok").getAsBoolean());
        assertEquals("path blocked", envelope.get("message").getAsString());
        assertEquals(7, envelope.getAsJsonObject("report").getAsJsonObject("body").get("health").getAsInt());
    }

    @Test
    void missingOrIncompatibleReportKeepsTheServerError() throws Exception {
        var client = new ToolCallClient((id, tool, args, module) -> {});
        for (String payload : List.of("", "{", "{}", "{\"subject\":\"BODY\",\"outcome\":\"FUTURE_STATE\"}")) {
            var reply = TianshuTools.callJson(REMOTE, new JsonObject(), ToolCaller.agent(false), ToolSide.CLIENT);
            client.receiveResult(lastRequestId.get(), false, payload, "TIMEOUT", "too slow");
            var envelope = reply.get(2, TimeUnit.SECONDS);
            assertEquals("TIMEOUT", envelope.get("code").getAsString());
            assertEquals("too slow", envelope.get("message").getAsString());
            assertFalse(envelope.has("report"));
        }
    }

    @Test
    void aRefusedCallReportsItsCode() throws Exception {
        CompletableFuture<JsonObject> envelope = TianshuTools.callJson(REMOTE, JsonParser.parseString("{}"),
                ToolCaller.agent(false));
        ConnectionToolChannel.fail(lastRequestId.get(), ToolError.NO_PERMISSION, "not an operator");

        JsonObject result = envelope.get(2, TimeUnit.SECONDS);
        assertFalse(result.get("ok").getAsBoolean());
        assertEquals("NO_PERMISSION", result.get("code").getAsString());
    }

    @Test
    void anUnansweredCallTimesOut() throws Exception {
        var control = new CompletableFuture<ToolId>();
        TianshuRuntimePorts.register(ToolTransport.class, (requestId, id, args, caller, timeout) -> {
            if (args.getAsJsonObject().has("requestId")) {
                control.complete(id);
            }
        });
        TianshuTools.registerBuiltin(new RemoteTool(ToolId.of("test", "slow-remote"), ToolCategory.SERVER_READ,
                ToolPolicy.forCategory(ToolCategory.SERVER_READ).withTimeout(100)));
        try {
            JsonObject result = TianshuTools.callJson(ToolId.of("test", "slow-remote"),
                            JsonParser.parseString("{}"), ToolCaller.agent(false))
                    .get(2, TimeUnit.SECONDS);
            assertFalse(result.get("ok").getAsBoolean());
            assertEquals("TIMEOUT", result.get("code").getAsString());
            assertTrue(TianshuTools.isUnconfirmed(result));
            assertEquals(ReservedToolCalls.REQUEST_STOP, control.get(2, TimeUnit.SECONDS));
        } finally {
            TianshuTools.unregister(ToolId.of("test", "slow-remote"));
        }
    }

    @Test
    void timeoutStopIsSentOnlyAfterTheOriginalRequestHasBeenHandedOff() throws Exception {
        ToolId slow = ToolId.of("test", "slow-send");
        var sent = Collections.synchronizedList(new ArrayList<String>());
        TianshuRuntimePorts.register(ToolTransport.class, (requestId, id, args, caller, timeout) -> {
            if (id.equals(slow)) {
                try {
                    Thread.sleep(100);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("request send interrupted", interrupted);
                }
                sent.add("request");
            } else if (id.equals(ReservedToolCalls.REQUEST_STOP)) {
                sent.add("stop");
            }
        });
        TianshuTools.registerBuiltin(new RemoteTool(slow, ToolCategory.SERVER_READ,
                ToolPolicy.forCategory(ToolCategory.SERVER_READ).withTimeout(20)));
        try {
            JsonObject result = TianshuTools.callJson(slow, new JsonObject(), ToolCaller.agent(false))
                    .get(2, TimeUnit.SECONDS);

            assertEquals("TIMEOUT", result.get("code").getAsString());
            assertEquals(List.of("request", "stop"), sent);
        } finally {
            TianshuTools.unregister(slow);
        }
    }

    @Test
    void disconnectLeavesTheOutstandingActionUnconfirmed() {
        var waiting = TianshuTools.callJson(REMOTE, new JsonObject(), ToolCaller.agent(false));
        ConnectionToolChannel.abandonConnection("connection ended");
        var failure = waiting.join();
        assertEquals("UNAVAILABLE", failure.get("code").getAsString());
        assertTrue(TianshuTools.isUnconfirmed(failure));
    }

    @Test
    void aLateReplyFromThePreviousConnectionCannotCompleteARetriedRequest() throws Exception {
        ToolCaller caller = ToolCaller.agent(false);
        ToolCallHandle previous = TianshuTools.callHandled(REMOTE, new JsonObject(), caller,
                ToolSide.CLIENT, "same-request");
        String previousWireId = lastRequestId.get();

        ConnectionToolChannel.abandonConnection("server changed");
        assertEquals("UNAVAILABLE", previous.result().get(2, TimeUnit.SECONDS).get("code").getAsString());

        ToolCallHandle current = TianshuTools.callHandled(REMOTE, new JsonObject(), caller,
                ToolSide.CLIENT, "same-request");
        String currentWireId = lastRequestId.get();
        assertFalse(previousWireId.equals(currentWireId));

        ConnectionToolChannel.complete(previousWireId, JsonParser.parseString("{\"reply\":\"stale\"}"));
        assertFalse(current.result().isDone());

        ConnectionToolChannel.complete(currentWireId, JsonParser.parseString("{\"reply\":\"current\"}"));
        JsonObject reply = current.result().get(2, TimeUnit.SECONDS);
        assertTrue(reply.get("ok").getAsBoolean(), reply.toString());
        assertEquals("current", reply.getAsJsonObject("result").get("reply").getAsString());
    }

    @Test
    void withoutATransportServerToolsAreInvisibleAndUnavailable() throws Exception {
        TianshuRuntimePorts.clear();

        assertTrue(TianshuTools.catalog(ToolCaller.agent(false)).stream()
                .noneMatch(spec -> spec.id().equals(REMOTE)));

        JsonObject result = TianshuTools.callJson(REMOTE, JsonParser.parseString("{}"), ToolCaller.agent(false))
                .get(2, TimeUnit.SECONDS);
        assertFalse(result.get("ok").getAsBoolean());
        assertEquals("UNSUPPORTED_SIDE", result.get("code").getAsString());
    }

    @Test
    void aLateAnswerForAnUnknownRequestIsIgnored() {
        ConnectionToolChannel.complete("tool-unknown", JsonParser.parseString("{}"));
        ConnectionToolChannel.fail("tool-unknown", ToolError.FAILED, "late");
    }

    // ---------------------------------------------------------------- fixtures

    public static final class Args {
        public String text;
    }

    public static final class Answer {
        public String reply;
    }

    private static final class RemoteTool implements TianshuTool<Args, Answer> {
        private final ToolId id;
        private final ToolCategory category;
        private final ToolPolicy policy;

        RemoteTool(ToolId id, ToolCategory category, ToolPolicy policy) {
            this.id = id;
            this.category = category;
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
            return "Runs on the server; a test double.";
        }

        @Override
        public Type argsType() {
            return Args.class;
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
        public CompletableFuture<Answer> invoke(ToolContext context, Args args) {
            return CompletableFuture.completedFuture(new Answer());
        }
    }
}
