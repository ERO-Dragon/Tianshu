package com.rheinmetal.tianshu.client.tool;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.rheinmetal.tianshu.api.tool.TianshuTools;
import com.rheinmetal.tianshu.api.tool.ToolCaller;
import com.rheinmetal.tianshu.api.tool.ToolError;
import com.rheinmetal.tianshu.api.tool.ToolException;
import com.rheinmetal.tianshu.api.tool.ToolId;
import com.rheinmetal.tianshu.api.tool.ToolTransport;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The client half of the tool channel. It is transport-agnostic: the loader supplies a {@link RequestSender}, and
 * decoded packets arrive as plain fields. Every generation used to carry its own copy of this state machine; it
 * lives here once now.
 *
 * <p>The catalog packet is what marks the server component as reachable; until it arrives {@link #available()} is
 * false, so server tools stay invisible instead of timing out against a server that does not speak this channel.</p>
 */
public final class ToolCallClient implements ToolTransport {

    /** Sends one encoded call through the loader's channel. */
    @FunctionalInterface
    public interface RequestSender {
        void send(String requestId, String toolId, String argsJson, String callerModule);
    }

    private final RequestSender sender;
    private final AtomicBoolean catalogReceived = new AtomicBoolean();

    public ToolCallClient(RequestSender sender) {
        this.sender = Objects.requireNonNull(sender, "sender");
    }

    @Override
    public boolean available() {
        return catalogReceived.get();
    }

    @Override
    public void send(String requestId, ToolId id, JsonElement args, ToolCaller caller, long timeoutMillis) {
        // An empty module identifies the connected player. Only the server can establish a body caller.
        String module = switch (caller.kind()) {
            case MOD, AGENT -> caller.id();
            case PLAYER -> "";
            case BODY -> throw new ToolException(ToolError.UNSUPPORTED_ACTOR,
                    "a body caller can only run on the server");
        };
        sender.send(requestId, id.toString(), args == null ? "{}" : args.toString(), module);
    }

    public void receiveCatalog(List<com.rheinmetal.tianshu.api.tool.ToolCatalogEntry> tools) {
        ServerToolDeclarations.synchronize(tools);
        catalogReceived.set(true);
    }

    public void receiveResult(String requestId, boolean ok, String valueJson, String errorCode, String message) {
        JsonElement value = null;
        try {
            if (ok || (valueJson != null && !valueJson.isBlank())) {
                value = JsonParser.parseString(valueJson);
            }
        } catch (RuntimeException malformed) {
            if (ok) {
                ConnectionToolChannel.fail(requestId, ToolError.FAILED, "the server sent a malformed result");
                return;
            }
            // An optional failure payload can be ignored. The code and message are still authoritative.
        }
        if (ok) {
            ConnectionToolChannel.complete(requestId, value);
        } else {
            ConnectionToolChannel.fail(requestId, ToolError.fromWire(errorCode, ToolError.FAILED), message,
                    TianshuTools.readActionReport(value));
        }
    }

    /**
     * The client left the server; server tools become unreachable and their declarations are withdrawn.
     *
     * <p>Pending calls belong to the connection that just closed: they are ended here with {@code UNAVAILABLE} instead of
     * waiting out their timeouts, which kept the previous server's work holding this caller's concurrency slots.</p>
     */
    public void onDisconnect() {
        catalogReceived.set(false);
        ServerToolDeclarations.deactivateAll();
        ConnectionToolChannel.abandonConnection("the connection to that server ended");
    }
}
