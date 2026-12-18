package com.rheinmetal.tianshu.client.tool;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.api.assembly.TianshuRuntimePorts;
import com.rheinmetal.tianshu.api.entity.BodyFailure;
import com.rheinmetal.tianshu.api.game.ActionReport;
import com.rheinmetal.tianshu.api.assembly.TickSignals;
import com.rheinmetal.tianshu.api.tool.CancellationSignal;
import com.rheinmetal.tianshu.api.tool.ReservedToolCalls;
import com.rheinmetal.tianshu.api.tool.ServerToolChannel;
import com.rheinmetal.tianshu.api.tool.TianshuTools;
import com.rheinmetal.tianshu.api.tool.ToolCaller;
import com.rheinmetal.tianshu.api.tool.ToolConcurrency;
import com.rheinmetal.tianshu.api.tool.ToolError;
import com.rheinmetal.tianshu.api.tool.ToolException;
import com.rheinmetal.tianshu.api.tool.ToolId;
import com.rheinmetal.tianshu.api.tool.ToolTransport;
import com.rheinmetal.tianshu.api.tool.ToolWireLimits;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The bridge from the registry to the server component.
 *
 * <p>It is installed once per process and stays installed: {@link #available()} asks the transport whether a
 * connection exists right now, so leaving a world or joining one without the server component simply makes server
 * tools invisible instead of leaving a stale channel behind.</p>
 *
 * <p>The platform's transport calls {@link #complete} / {@link #fail} when the answer arrives; the pending map is
 * the client half of the correlation.</p>
 */
public final class ConnectionToolChannel implements ServerToolChannel {

    private static final ConnectionToolChannel INSTANCE = new ConnectionToolChannel();
    private static final int MAX_PENDING = ToolConcurrency.MAX_PENDING;
    private static final int MAX_IN_FLIGHT_PER_CALLER = ToolConcurrency.MAX_IN_FLIGHT_PER_CALLER;

    private record Pending(ToolCaller caller, ToolTransport transport, CompletableFuture<JsonElement> result) {
    }

    private final Map<String, Pending> pending = new HashMap<>();

    private ConnectionToolChannel() {
    }

    /** Installs the channel on the tool registry. Safe to call more than once. */
    public static void install() {
        TianshuTools.installServerChannel(INSTANCE);
    }

    /**
     * Ends every call that was waiting on the connection that just closed.
     *
     * <p>A call belongs to the connection it was sent on. Left pending, it kept its per-caller slot until its own timeout,
     * so a quick switch of servers answered {@code BUSY} to the first calls on the new one, and a late packet from the
     * old server could still complete a request the new one knew nothing about.</p>
     */
    public static void abandonConnection(String message) {
        String reason = message == null || message.isBlank() ? "the connection ended" : message;
        INSTANCE.failAll(new ToolException(ToolError.UNAVAILABLE, reason));
    }

    /** Drops the channel and fails every pending call with {@code UNSUPPORTED_SIDE}. */
    public static void uninstall() {
        INSTANCE.failAll(new ToolException(ToolError.UNSUPPORTED_SIDE, "the server connection is closed"));
        TianshuTools.uninstallServerChannel();
    }

    /** The platform hands one result back. Unknown ids are ignored: they already timed out or were cancelled. */
    public static void complete(String requestId, JsonElement result) {
        Pending call = INSTANCE.take(requestId);
        if (call != null) {
            call.result().complete(result);
        }
    }

    /**
     * Asks the server for its current catalogue and activates the declarations it names. This is how a tool that
     * appeared after login (a reloaded server plugin, for example) becomes visible without a new packet type.
     */
    public static CompletableFuture<Void> refreshCatalog() {
        JsonObject args = new JsonObject();
        // Match the connection-wide login catalogue. The server supplies the player identity and permission.
        return INSTANCE.call(ReservedToolCalls.CATALOG, args, ToolCaller.player("", false), 5_000L)
                .thenAccept(value -> {
                    if (value == null || !value.isJsonObject()) {
                        return;
                    }
                    JsonObject result = value.getAsJsonObject();
                    if (!result.has("tools") || !result.get("tools").isJsonArray()) {
                        return;
                    }
                    JsonArray tools = result.getAsJsonArray("tools");
                    List<com.rheinmetal.tianshu.api.tool.ToolCatalogEntry> entries = new ArrayList<>();
                    for (JsonElement element : tools) {
                        if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) {
                            entries.add(ServerToolDeclarations.legacyEntry(element.getAsString()));
                            continue;
                        }
                        if (element.isJsonObject()) {
                            JsonObject tool = element.getAsJsonObject();
                            if (tool.has("id")) {
                                entries.add(new com.rheinmetal.tianshu.api.tool.ToolCatalogEntry(
                                        tool.get("id").getAsString(),
                                        tool.has("enabled") && tool.get("enabled").getAsBoolean()));
                            }
                        }
                    }
                    ServerToolDeclarations.synchronize(entries);
                });
    }

    /** The platform reports a failed call (refused, malformed, transport error). */
    public static void fail(String requestId, ToolError code, String message) {
        fail(requestId, code, message, null);
    }

    static void fail(String requestId, ToolError code, String message, ActionReport report) {
        Pending call = INSTANCE.take(requestId);
        if (call != null) {
            call.result().completeExceptionally(BodyFailure.fromId(message)
                    .filter(reason -> report == null && reason.code() == code)
                    .<ToolException>map(BodyFailure::exception)
                    .orElseGet(() -> ToolException.carrying(code, message == null ? code.name() : message, report)));
        }
    }

    /** True when the current session has a transport that can reach the server component. */
    public static boolean isAvailable() {
        return INSTANCE.available();
    }

    @Override
    public boolean available() {
        return TianshuRuntimePorts.find(ToolTransport.class).map(ToolTransport::available).orElse(false);
    }

    @Override
    public CompletableFuture<JsonElement> call(ToolId id, JsonElement args, ToolCaller caller, long timeoutMillis) {
        return call(id, args, caller, timeoutMillis, CancellationSignal.NEVER);
    }

    @Override
    public CompletableFuture<JsonElement> call(ToolId id, JsonElement args, ToolCaller caller, long timeoutMillis,
                                               CancellationSignal cancellation) {
        return send("tool-" + UUID.randomUUID(), id, args, caller, timeoutMillis, cancellation);
    }

    @Override
    public CompletableFuture<JsonElement> call(String requestId, ToolId id, JsonElement args, ToolCaller caller,
                                               long timeoutMillis) {
        return send(requestId, id, args, caller, timeoutMillis, CancellationSignal.NEVER);
    }

    private CompletableFuture<JsonElement> send(String requestId, ToolId id, JsonElement args, ToolCaller caller,
                                                long timeoutMillis, CancellationSignal cancellation) {
        Optional<ToolTransport> transport = TianshuRuntimePorts.find(ToolTransport.class);
        if (transport.isEmpty() || !transport.get().available()) {
            return CompletableFuture.failedFuture(
                    new ToolException(ToolError.UNSUPPORTED_SIDE, "tool " + id + " needs the server component"));
        }
        if (requestId == null || requestId.length() > ToolWireLimits.MAX_REQUEST_ID) {
            return CompletableFuture.failedFuture(new ToolException(ToolError.INVALID_ARGS, "invalid requestId"));
        }
        var owner = caller.identity();
        String wireId = wireId(owner, requestId);
        Pending call;
        synchronized (pending) {
            Pending running = pending.get(wireId);
            if (running != null) {
                return running.result();
            }
            if (pending.size() >= MAX_PENDING || pending.values().stream()
                    .filter(p -> owner.equals(p.caller().identity())).count() >= MAX_IN_FLIGHT_PER_CALLER) {
                return CompletableFuture.failedFuture(new ToolException(ToolError.BUSY, "too many calls in flight"));
            }
            call = new Pending(caller, transport.get(), new CompletableFuture<>());
            pending.put(wireId, call);
        }
        // A transport may synchronously deliver a reply. Never invoke it or a waiter's callbacks under the map lock.
        try {
            if (!call.result().isDone()) {
                call.transport().send(wireId, id, args, caller, timeoutMillis);
            }
        } catch (ToolException refusal) {
            call.result().completeExceptionally(refusal);
        } catch (RuntimeException failure) {
            call.result().completeExceptionally(
                    new ToolException(ToolError.FAILED, "could not send the tool request", failure));
        }
        if (cancellation != CancellationSignal.NEVER && !call.result().isDone()) {
            // Poll only the local cancellation flag while this remote action owns its slot.
            var requested = new AtomicBoolean();
            var watch = TickSignals.subscribe(TickSignals.TICK, ignored -> {
                if (!call.result().isDone() && cancellation.isCancelled() && requested.compareAndSet(false, true)) {
                    sendControl(ReservedToolCalls.REQUEST_STOP, wireId, call);
                }
            });
            call.result().whenComplete((reply, error) -> watch.close());
        }
        // Attach after send so even a concurrent cancellation is forwarded after the original packet.
        call.result().orTimeout(timeoutMillis, TimeUnit.MILLISECONDS).whenComplete((value, failure) -> {
            boolean removed;
            synchronized (pending) {
                removed = pending.remove(wireId, call);
            }
            if (removed && (call.result().isCancelled() || failure instanceof TimeoutException)) {
                sendControl(ReservedToolCalls.CANCEL, wireId, call);
            }
        });
        return call.result();
    }

    // Replies only carry the wire id. Qualify the caller's retry id before sending it so two modules
    // on one connection can choose the same id and each receive (or retry) its own reply.
    private static String wireId(ToolCaller.Identity owner, String requestId) {
        JsonArray key = new JsonArray();
        key.add(owner.kind().name());
        key.add(owner.id());
        key.add(owner.actingFor());
        key.add(requestId);
        return "tool-" + UUID.nameUUIDFromBytes(key.toString().getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public boolean cancel(String requestId, ToolCaller caller) {
        Pending call;
        synchronized (pending) {
            call = pending.get(wireId(caller.identity(), requestId));
        }
        return call != null && !call.result().isDone() && call.result().cancel(false);
    }

    private static void sendControl(ToolId control, String wireId, Pending call) {
        JsonObject args = new JsonObject();
        args.addProperty("requestId", wireId);
        try {
            call.transport().send("cancel-" + UUID.randomUUID(), control, args, call.caller(), 2_000L);
        } catch (RuntimeException ignored) {
            // The action's own deadline still bounds a request if the connection disappears.
        }
    }

    private Pending take(String wireId) {
        synchronized (pending) {
            return pending.remove(wireId);
        }
    }

    private void failAll(ToolException failure) {
        List<Pending> abandoned;
        synchronized (pending) {
            abandoned = List.copyOf(pending.values());
            pending.clear();
        }
        abandoned.forEach(call -> call.result().completeExceptionally(failure));
    }
}
