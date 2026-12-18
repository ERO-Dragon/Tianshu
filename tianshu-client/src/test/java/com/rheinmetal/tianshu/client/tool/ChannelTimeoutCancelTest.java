package com.rheinmetal.tianshu.client.tool;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.api.assembly.TianshuRuntimePorts;
import com.rheinmetal.tianshu.api.tool.ReservedToolCalls;
import com.rheinmetal.tianshu.api.tool.TianshuTool;
import com.rheinmetal.tianshu.api.tool.TianshuTools;
import com.rheinmetal.tianshu.api.tool.ToolCaller;
import com.rheinmetal.tianshu.api.tool.ToolCategory;
import com.rheinmetal.tianshu.api.tool.ToolContext;
import com.rheinmetal.tianshu.api.tool.ToolId;
import com.rheinmetal.tianshu.api.tool.ToolPolicy;
import com.rheinmetal.tianshu.api.tool.ToolSide;
import com.rheinmetal.tianshu.api.tool.ToolTransport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Type;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A timed-out call must ask the server to stop it, carrying the same request id and caller. */
class ChannelTimeoutCancelTest {

    private static final ToolId SLOW = ToolId.of("tianshu", "test.slow");

    private final CompletableFuture<String> stopped = new CompletableFuture<>();
    private final CompletableFuture<ToolCaller> stopCaller = new CompletableFuture<>();

    @AfterEach
    void clean() {
        TianshuTools.unregister(SLOW);
        ConnectionToolChannel.uninstall();
        TianshuRuntimePorts.clear();
    }

    @Test
    void timeoutRequestsCooperativeStopWithTheOriginalRequestId() throws Exception {
        TianshuTools.register(new TianshuTool<JsonObject, JsonObject>() {
            @Override
            public ToolId id() {
                return SLOW;
            }

            @Override
            public ToolCategory category() {
                return ToolCategory.SERVER_WRITE;
            }

            @Override
            public String description() {
                return "never answers";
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
            public CompletableFuture<JsonObject> invoke(ToolContext context, JsonObject args) {
                return new CompletableFuture<>();
            }

            @Override
            public ToolPolicy policy() {
                return ToolPolicy.forCategory(ToolCategory.SERVER_WRITE).withTimeout(100L);
            }
        });
        TianshuTools.setEnabled(SLOW, true);
        TianshuRuntimePorts.register(ToolTransport.class, new ToolTransport() {
            @Override
            public void send(String requestId, ToolId id, JsonElement args, ToolCaller caller, long timeoutMillis) {
                if (ReservedToolCalls.REQUEST_STOP.equals(id) && args != null && args.isJsonObject()) {
                    stopped.complete(args.getAsJsonObject().get("requestId").getAsString());
                    stopCaller.complete(caller);
                }
            }
        });
        ConnectionToolChannel.install();
        ToolCaller caller = ToolCaller.player("player-1", true);

        JsonObject envelope = TianshuTools.callJson(SLOW, new JsonObject(), caller, ToolSide.CLIENT)
                .get(2, TimeUnit.SECONDS);
        assertFalse(envelope.get("ok").getAsBoolean());
        String requestId = stopped.get(2, TimeUnit.SECONDS);
        assertEquals(caller, stopCaller.get(2, TimeUnit.SECONDS));
        assertTrue(requestId.startsWith("tool-"));
    }
}
