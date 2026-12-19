package com.rheinmetal.tianshu.client.tool;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.api.agent.AgentSession;
import com.rheinmetal.tianshu.api.assembly.TianshuRuntimePorts;
import com.rheinmetal.tianshu.api.entity.ActionOutcome;
import com.rheinmetal.tianshu.api.game.ActionReport;
import com.rheinmetal.tianshu.api.game.ActionSubject;
import com.rheinmetal.tianshu.api.tool.ServerToolDispatch;
import com.rheinmetal.tianshu.api.tool.ServerToolChannel;
import com.rheinmetal.tianshu.api.tool.StopRequestStatus;
import com.rheinmetal.tianshu.api.tool.TianshuTool;
import com.rheinmetal.tianshu.api.tool.TianshuTools;
import com.rheinmetal.tianshu.api.tool.ToolCallHandle;
import com.rheinmetal.tianshu.api.tool.ToolCaller;
import com.rheinmetal.tianshu.api.tool.ToolCategory;
import com.rheinmetal.tianshu.api.tool.ToolContext;
import com.rheinmetal.tianshu.api.tool.ToolError;
import com.rheinmetal.tianshu.api.tool.ToolException;
import com.rheinmetal.tianshu.api.tool.ToolId;
import com.rheinmetal.tianshu.api.tool.ToolTransport;
import com.rheinmetal.tianshu.api.tool.ToolPolicy;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Type;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** End-to-end through the real channel and the real dispatcher, with only the network replaced. */
class PlatformContractTest {

    private static final ToolId ECHO = ToolId.of("test", "contract.echo");
    private static final ToolId BLOCK = ToolId.of("test", "contract.block");
    private final CompletableFuture<JsonObject> action = new CompletableFuture<>();
    private final AtomicReference<ToolContext> actionContext = new AtomicReference<>();
    private final AtomicBoolean holdNextReply = new AtomicBoolean();
    private final AtomicReference<ServerToolDispatch.Reply> heldReply = new AtomicReference<>();

    @BeforeEach
    void setUp() {
        TianshuTools.registerBuiltin(new ContractTool(ECHO, CompletableFuture.completedFuture(payload("pong")),
                new AtomicReference<>()));
        TianshuTools.registerBuiltin(new ContractTool(BLOCK, action, actionContext));
        var client = new ToolCallClient((requestId, id, args, module) -> {});
        TianshuRuntimePorts.register(ToolTransport.class, (requestId, id, args, caller, timeoutMillis) ->
                ServerToolDispatch.respond(caller, requestId, id.toString(), args == null ? "{}" : args.toString())
                        .whenComplete((reply, failure) -> {
                            if (failure != null) {
                                ConnectionToolChannel.fail(requestId, ToolError.FAILED, failure.getMessage());
                            } else if (holdNextReply.compareAndSet(true, false)) {
                                heldReply.set(reply);
                            } else {
                                client.receiveResult(reply.requestId(), reply.ok(), reply.valueJson(),
                                        reply.errorCode(), reply.message());
                            }
                        }));
        ConnectionToolChannel.install();
    }

    @AfterEach
    void clean() {
        ConnectionToolChannel.uninstall();
        TianshuTools.unregister(ECHO);
        TianshuTools.unregister(BLOCK);
        ServerToolDispatch.clear();
        TianshuRuntimePorts.clear();
    }

    @Test
    void aCallTraversesChannelAndDispatchWithMetadata() throws Exception {
        JsonObject envelope = TianshuTools.callJson(ECHO, new JsonObject(), ToolCaller.agent(false))
                .get(2, TimeUnit.SECONDS);

        assertTrue(envelope.get("ok").getAsBoolean());
        assertEquals("pong", envelope.getAsJsonObject("result").get("value").getAsString());
        assertTrue(envelope.get("durationMs").getAsLong() >= 0);
        assertTrue(envelope.get("bytes").getAsInt() > 0);
    }

    @Test
    void legacyHandleAndChannelImplementationsKeepTheirDefaultStopContract() {
        var handleResult = new CompletableFuture<JsonObject>();
        ToolCallHandle legacyHandle = new ToolCallHandle() {
            @Override
            public String requestId() {
                return "legacy";
            }

            @Override
            public CompletableFuture<JsonObject> result() {
                return handleResult;
            }

            @Override
            public boolean cancel() {
                return false;
            }
        };
        assertFalse(legacyHandle.requestStop());
        assertEquals(StopRequestStatus.UNSUPPORTED, legacyHandle.requestStopStatus());
        handleResult.complete(new JsonObject());
        assertEquals(StopRequestStatus.ALREADY_FINISHED, legacyHandle.requestStopStatus());

        var channelResult = new CompletableFuture<JsonElement>();
        ServerToolChannel.Call legacyCall = new ServerToolChannel.Call() {
            @Override
            public CompletableFuture<JsonElement> result() {
                return channelResult;
            }

            @Override
            public boolean cancel() {
                return false;
            }

            @Override
            public boolean timeout() {
                return false;
            }
        };
        assertFalse(legacyCall.requestStop());
        assertEquals(StopRequestStatus.UNSUPPORTED, legacyCall.requestStopStatus());
        channelResult.complete(new JsonObject());
        assertEquals(StopRequestStatus.ALREADY_FINISHED, legacyCall.requestStopStatus());
    }

    @Test
    void aServerWaitTimeoutReachesTheClientAsUnconfirmed() throws Exception {
        var waiting = TianshuTools.callJson(BLOCK, new JsonObject(), ToolCaller.agent(false));
        action.completeExceptionally(new TimeoutException());
        var failure = waiting.get(2, TimeUnit.SECONDS);
        assertEquals("TIMEOUT", failure.get("code").getAsString());
        assertTrue(TianshuTools.isUnconfirmed(failure));
        assertFalse(failure.has("report"));
    }

    @Test
    void aTimedOutWaitCanRetryTheCachedActionResultWithoutRunningTwice() throws Exception {
        ToolId slowId = ToolId.of("test", "contract.slow");
        var slow = new SlowContractTool(slowId);
        TianshuTools.registerBuiltin(slow);
        ToolCaller caller = ToolCaller.agent(false);
        try {
            holdNextReply.set(true);
            ToolCallHandle first = TianshuTools.callHandled(slowId, new JsonObject(), caller,
                    com.rheinmetal.tianshu.api.tool.ToolSide.CLIENT, "same-action");
            CompletableFuture<JsonObject> retried = first.result().thenCompose(failure -> {
                assertEquals("TIMEOUT", failure.get("code").getAsString());
                assertTrue(TianshuTools.isUnconfirmed(failure));
                assertTrue(heldReply.get() != null, "the server must have completed and cached the original action");

                ToolCallHandle retry = TianshuTools.callHandled(slowId, new JsonObject(), caller,
                        com.rheinmetal.tianshu.api.tool.ToolSide.CLIENT, "same-action");
                return retry.result();
            });

            JsonObject result = retried.get(2, TimeUnit.SECONDS);
            assertTrue(result.get("ok").getAsBoolean());
            assertEquals("original action", result.getAsJsonObject("result").get("value").getAsString());
            assertEquals(1, slow.calls.get());
        } finally {
            TianshuTools.unregister(slowId);
        }
    }

    @Test
    void aConfirmedActionTimeoutReachesTheClientWithItsReport() throws Exception {
        var waiting = TianshuTools.callJson(BLOCK, new JsonObject(), ToolCaller.agent(false));
        var report = ActionReport.of(ActionSubject.BODY, ActionOutcome.TIMED_OUT, "expired");
        action.completeExceptionally(ToolException.carrying(ToolError.TIMEOUT, "expired", report));
        var failure = waiting.get(2, TimeUnit.SECONDS);
        assertEquals("TIMEOUT", failure.get("code").getAsString());
        assertFalse(TianshuTools.isUnconfirmed(failure));
        assertEquals(report, TianshuTools.readActionReport(failure.get("report")));
    }

    @Test
    void aCooperativeStopWaitsForTheServerToRelinquishTheAction() throws Exception {
        var handle = AgentSession.client(ToolCaller.agent(false)).callHandled(BLOCK, new JsonObject());
        assertEquals(StopRequestStatus.ACCEPTED, handle.requestStopStatus());
        assertTrue(actionContext.get().cancellation().isCancelled());
        assertFalse(handle.requestStop());
        assertEquals(StopRequestStatus.ALREADY_REQUESTED, handle.requestStopStatus());
        assertFalse(handle.result().isDone());

        var report = ActionReport.of(ActionSubject.BODY, ActionOutcome.STOPPED, "stopped");
        action.completeExceptionally(ToolException.carrying(ToolError.CANCELLED, "stopped", report));
        var receipt = handle.result().get(2, TimeUnit.SECONDS);
        assertEquals("CANCELLED", receipt.get("code").getAsString());
        assertFalse(TianshuTools.isUnconfirmed(receipt));
        assertEquals(report, TianshuTools.readActionReport(receipt.get("report")));
        assertEquals(StopRequestStatus.ALREADY_FINISHED, handle.requestStopStatus());
        assertFalse(handle.requestStop());
    }

    @Test
    void successRacingWithAStopReachesTheOriginalCaller() throws Exception {
        var handle = AgentSession.client(ToolCaller.agent(false)).callHandled(BLOCK, new JsonObject());
        assertEquals(StopRequestStatus.ACCEPTED, handle.requestStopStatus());
        action.complete(payload("finished"));
        var receipt = handle.result().get(2, TimeUnit.SECONDS);
        assertTrue(receipt.get("ok").getAsBoolean());
        assertEquals("finished", receipt.getAsJsonObject("result").get("value").getAsString());
        assertEquals(StopRequestStatus.ALREADY_FINISHED, handle.requestStopStatus());
    }

    @Test
    void failureRacingWithAStopKeepsItsReasonAndReport() throws Exception {
        var handle = AgentSession.client(ToolCaller.agent(false)).callHandled(BLOCK, new JsonObject());
        assertEquals(StopRequestStatus.ACCEPTED, handle.requestStopStatus());
        var report = ActionReport.of(ActionSubject.BODY, ActionOutcome.FAILED, "blocked");
        action.completeExceptionally(ToolException.carrying(ToolError.FAILED, "blocked", report));
        var receipt = handle.result().get(2, TimeUnit.SECONDS);
        assertEquals("FAILED", receipt.get("code").getAsString());
        assertEquals("blocked", receipt.get("message").getAsString());
        assertFalse(TianshuTools.isUnconfirmed(receipt));
        assertEquals(report, TianshuTools.readActionReport(receipt.get("report")));
        assertEquals(StopRequestStatus.ALREADY_FINISHED, handle.requestStopStatus());
    }

    @Test
    void cancellingAHandledCallEndsTheWaitWithoutConfirmingTheActionStopped() throws Exception {
        ToolCallHandle handle = TianshuTools.callHandled(BLOCK, new JsonObject(), ToolCaller.agent(false),
                com.rheinmetal.tianshu.api.tool.ToolSide.CLIENT);
        assertFalse(handle.result().isDone());
        assertTrue(handle.cancel());

        JsonObject envelope = handle.result().get(2, TimeUnit.SECONDS);
        assertFalse(envelope.get("ok").getAsBoolean());
        assertEquals("CANCELLED", envelope.get("code").getAsString());
        assertTrue(TianshuTools.isUnconfirmed(envelope));
    }

    private static JsonObject payload(String value) {
        JsonObject object = new JsonObject();
        object.addProperty("value", value);
        return object;
    }

    private record ContractTool(ToolId id, CompletableFuture<JsonObject> result, AtomicReference<ToolContext> active)
            implements TianshuTool<JsonObject, JsonObject> {

        @Override
        public ToolCategory category() {
            return ToolCategory.SERVER_READ;
        }

        @Override
        public String description() {
            return "Contract test tool.";
        }

        @Override
        public ToolPolicy policy() {
            return ToolPolicy.forCategory(category()).withCancelable(id.equals(BLOCK));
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
            active.set(context);
            return result;
        }
    }

    private static final class SlowContractTool implements TianshuTool<JsonObject, JsonObject> {
        private final ToolId id;
        private final AtomicInteger calls = new AtomicInteger();

        private SlowContractTool(ToolId id) {
            this.id = id;
        }

        @Override
        public ToolId id() {
            return id;
        }

        @Override
        public ToolCategory category() {
            return ToolCategory.SERVER_READ;
        }

        @Override
        public String description() {
            return "A delayed action used to verify request replay.";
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
        public JsonObject argsSchema() {
            return new JsonObject();
        }

        @Override
        public ToolPolicy policy() {
            return ToolPolicy.forCategory(category()).withTimeout(100L);
        }

        @Override
        public CompletableFuture<JsonObject> invoke(ToolContext context, JsonObject args) {
            calls.incrementAndGet();
            return CompletableFuture.completedFuture(payload("original action"));
        }
    }
}
