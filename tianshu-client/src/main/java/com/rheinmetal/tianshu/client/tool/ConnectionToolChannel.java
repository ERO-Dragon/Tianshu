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
import com.rheinmetal.tianshu.api.tool.StopRequestStatus;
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
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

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
    private static final BooleanSupplier NO_CANCELLATION = () -> false;

    private static final class CallFuture extends CompletableFuture<JsonElement> {
        private volatile BooleanSupplier requestCancellation = NO_CANCELLATION;

        private void onCancellation(BooleanSupplier requestCancellation) {
            this.requestCancellation = requestCancellation;
        }

        private void disableCancellation() {
            requestCancellation = NO_CANCELLATION;
        }

        @Override
        public boolean cancel(boolean mayInterruptIfRunning) {
            return !isDone() && requestCancellation.getAsBoolean() && super.cancel(mayInterruptIfRunning);
        }
    }

    private static final class Pending {
        private final ToolCaller caller;
        private final ToolTransport transport;
        private final CallFuture result;
        private final CompletableFuture<JsonElement> response;
        private final CompletableFuture<Void> stopSignal;
        private boolean stopRequested;

        private Pending(ToolCaller caller, ToolTransport transport) {
            this.caller = caller;
            this.transport = transport;
            this.result = new CallFuture();
            this.response = new CompletableFuture<>();
            this.stopSignal = new CompletableFuture<>();
        }

        private ToolCaller caller() {
            return caller;
        }

        private ToolTransport transport() {
            return transport;
        }

        private CallFuture result() {
            return result;
        }

        private CompletableFuture<JsonElement> response() {
            return response;
        }

        private CompletableFuture<Void> stopSignal() {
            return stopSignal;
        }

        /** Called while holding the pending-map lock. */
        private boolean markStopRequested() {
            if (stopRequested) {
                return false;
            }
            stopRequested = true;
            return true;
        }
    }

    private record StartedCall(CompletableFuture<JsonElement> result, Supplier<StopRequestStatus> stopAction,
                               BooleanSupplier cancelRequest, BooleanSupplier expireWait) implements ServerToolChannel.Call {
        @Override
        public boolean requestStop() {
            return requestStopStatus() == StopRequestStatus.ACCEPTED;
        }

        @Override
        public StopRequestStatus requestStopStatus() {
            if (result.isDone()) {
                return StopRequestStatus.ALREADY_FINISHED;
            }
            return stopAction.get();
        }

        @Override
        public boolean cancel() {
            return cancelRequest.getAsBoolean();
        }

        @Override
        public boolean timeout() {
            return expireWait.getAsBoolean();
        }
    }

    private final Map<String, Pending> pending = new HashMap<>();
    private String connectionEpoch = UUID.randomUUID().toString();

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
        INSTANCE.failAll(ToolException.unconfirmed(ToolError.UNAVAILABLE, reason));
    }

    /** Drops the channel and fails every pending call with {@code UNSUPPORTED_SIDE}. */
    public static void uninstall() {
        INSTANCE.failAll(ToolException.unconfirmed(ToolError.UNSUPPORTED_SIDE, "the server connection is closed"));
        TianshuTools.uninstallServerChannel();
    }

    /** The platform hands one result back. Unknown ids are ignored: they already timed out or were cancelled. */
    public static void complete(String requestId, JsonElement result) {
        Pending call = INSTANCE.claim(requestId, null);
        if (call != null) {
            call.response().complete(result);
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

    static void fail(String requestId, ToolError code, String message, JsonElement payload) {
        Pending call = INSTANCE.claim(requestId, null);
        if (call == null) {
            return;
        }
        String detail = message == null ? code.name() : message;
        if (TianshuTools.isUnconfirmed(payload)) {
            ToolException failure = ToolException.unconfirmed(code, detail);
            call.response().completeExceptionally(failure);
            call.result().completeExceptionally(failure);
            return;
        }
        ActionReport report = TianshuTools.readActionReport(payload);
        ToolException failure = BodyFailure.fromId(message)
                .filter(reason -> report == null && reason.code() == code)
                .<ToolException>map(BodyFailure::exception)
                .orElseGet(() -> ToolException.carrying(code, detail, report));
        call.response().completeExceptionally(failure);
        call.result().completeExceptionally(failure);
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
        return startCall("tool-" + UUID.randomUUID(), id, args, caller, timeoutMillis, cancellation).result();
    }

    @Override
    public CompletableFuture<JsonElement> call(String requestId, ToolId id, JsonElement args, ToolCaller caller,
                                               long timeoutMillis) {
        return startCall(requestId, id, args, caller, timeoutMillis, CancellationSignal.NEVER).result();
    }

    @Override
    public CompletableFuture<JsonElement> call(String requestId, ToolId id, JsonElement args, ToolCaller caller,
                                               long timeoutMillis, CancellationSignal cancellation) {
        return startCall(requestId, id, args, caller, timeoutMillis, cancellation).result();
    }

    @Override
    public ServerToolChannel.Call startCall(String requestId, ToolId id, JsonElement args, ToolCaller caller,
                                            long timeoutMillis, CancellationSignal cancellation) {
        return send(requestId, id, args, caller, timeoutMillis,
                cancellation == null ? CancellationSignal.NEVER : cancellation);
    }

    private ServerToolChannel.Call send(String requestId, ToolId id, JsonElement args, ToolCaller caller,
                                        long timeoutMillis, CancellationSignal cancellation) {
        long startedAt = System.nanoTime();
        Optional<ToolTransport> transport = TianshuRuntimePorts.find(ToolTransport.class);
        if (transport.isEmpty() || !transport.get().available()) {
            return failedCall(new ToolException(ToolError.UNSUPPORTED_SIDE,
                    "tool " + id + " needs the server component"));
        }
        if (requestId == null || requestId.length() > ToolWireLimits.MAX_REQUEST_ID) {
            return failedCall(new ToolException(ToolError.INVALID_ARGS, "invalid requestId"));
        }
        var owner = caller.identity();
        String wireId;
        Pending call;
        synchronized (pending) {
            if (!transport.get().available()) {
                return failedCall(new ToolException(ToolError.UNSUPPORTED_SIDE,
                        "tool " + id + " needs the server component"));
            }
            wireId = wireId(owner, requestId, connectionEpoch);
            Pending running = pending.get(wireId);
            if (running != null) {
                return startedCall(wireId, running);
            }
            if (pending.size() >= MAX_PENDING || pending.values().stream()
                    .filter(p -> owner.equals(p.caller().identity())).count() >= MAX_IN_FLIGHT_PER_CALLER) {
                return failedCall(new ToolException(ToolError.BUSY, "too many calls in flight"));
            }
            call = new Pending(caller, transport.get());
            call.result().onCancellation(() -> cancelPending(wireId, call, false));
            pending.put(wireId, call);
        }
        // A transport may synchronously deliver a reply. Never invoke it or a waiter's callbacks under the map lock.
        try {
            if (!call.result().isDone()) {
                call.transport().send(wireId, id, args, caller, timeoutMillis);
                // A retry can already hold a handle to this same pending call. Forward its stop only
                // after the action has been handed off, once across all waiters and the deadline.
                call.stopSignal().thenRun(() -> sendControl(ReservedToolCalls.REQUEST_STOP, wireId, call));
            }
        } catch (ToolException refusal) {
            call.response().completeExceptionally(refusal);
        } catch (RuntimeException failure) {
            call.response().completeExceptionally(
                    new ToolException(ToolError.FAILED, "could not send the tool request", failure));
        }
        long elapsed = System.nanoTime() - startedAt;
        long remaining = TimeUnit.MILLISECONDS.toNanos(timeoutMillis) - Math.max(0L, elapsed);
        call.response().copy().orTimeout(Math.max(0L, remaining), TimeUnit.NANOSECONDS)
                .whenComplete((value, failure) -> finish(wireId, call, value, failure));
        if (cancellation != CancellationSignal.NEVER && !call.result().isDone()) {
            // Poll only the local cancellation flag while this remote action owns its slot.
            var watch = TickSignals.subscribe(TickSignals.TICK, ignored -> {
                if (!call.stopSignal().isDone() && cancellation.isCancelled()) {
                    requestStop(wireId, call);
                }
            });
            call.result().whenComplete((reply, error) -> watch.close());
        }
        return startedCall(wireId, call);
    }

    private static ServerToolChannel.Call failedCall(ToolException failure) {
        return new StartedCall(CompletableFuture.failedFuture(failure),
                () -> StopRequestStatus.UNSUPPORTED, NO_CANCELLATION, NO_CANCELLATION);
    }

    private static ServerToolChannel.Call startedCall(String wireId, Pending call) {
        return new StartedCall(call.result(), () -> INSTANCE.requestStop(wireId, call),
                () -> INSTANCE.cancelPending(wireId, call, true), () -> INSTANCE.timeoutPending(wireId, call));
    }

    private StopRequestStatus requestStop(String wireId, Pending expected) {
        StopRequestStatus status;
        synchronized (pending) {
            if (expected.response().isDone()) {
                return StopRequestStatus.ALREADY_FINISHED;
            }
            if (pending.get(wireId) != expected) {
                return expected.stopRequested ? StopRequestStatus.ALREADY_REQUESTED : StopRequestStatus.UNSUPPORTED;
            }
            status = expected.markStopRequested()
                    ? StopRequestStatus.ACCEPTED : StopRequestStatus.ALREADY_REQUESTED;
        }
        // Completing even a repeated signal is safe and lets this caller finish a prior request's interrupted handoff.
        // CompletableFuture runs the send callback at most once, and only after releasing the map lock.
        expected.stopSignal().complete(null);
        return status;
    }

    // Replies only carry the wire id. Qualify the caller's retry id before sending it so two modules
    // on one connection can choose the same id and each receive (or retry) its own reply.
    private static String wireId(ToolCaller.Identity owner, String requestId, String connectionEpoch) {
        JsonArray key = new JsonArray();
        key.add(connectionEpoch);
        key.add(owner.kind().name());
        key.add(owner.id());
        key.add(owner.actingFor());
        key.add(requestId);
        return "tool-" + UUID.nameUUIDFromBytes(key.toString().getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public boolean cancel(String requestId, ToolCaller caller) {
        String target = currentWireId(requestId, caller);
        return target != null && cancelPending(target, null, true);
    }

    @Override
    public boolean timeout(String requestId, ToolCaller caller) {
        String target = currentWireId(requestId, caller);
        return target != null && timeoutPending(target, null);
    }

    private boolean timeoutPending(String wireId, Pending expected) {
        // Retire this wait and request a stop before waking callers that may retry the same id.
        Pending call;
        synchronized (pending) {
            call = pending.get(wireId);
            if (call == null || (expected != null && call != expected)) {
                return false;
            }
            pending.remove(wireId);
            call.result().disableCancellation();
            call.markStopRequested();
        }
        // Completing the signal may synchronously send a packet, so it must stay outside the map lock.
        call.stopSignal().complete(null);
        ToolException timeout = ToolException.unconfirmed(ToolError.TIMEOUT,
                "the client stopped waiting before the action replied");
        call.response().completeExceptionally(timeout);
        call.result().completeExceptionally(timeout);
        return true;
    }

    private boolean cancelPending(String wireId, Pending expected, boolean completeResult) {
        Pending call = claim(wireId, expected);
        if (call == null) {
            return false;
        }
        sendControl(ReservedToolCalls.CANCEL, wireId, call);
        var cancelled = new java.util.concurrent.CancellationException(
                "the call was cancelled before the action replied");
        call.response().completeExceptionally(cancelled);
        if (completeResult) {
            call.result().completeExceptionally(cancelled);
        }
        return true;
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

    private String currentWireId(String requestId, ToolCaller caller) {
        if (requestId == null || caller == null) {
            return null;
        }
        synchronized (pending) {
            return wireId(caller.identity(), requestId, connectionEpoch);
        }
    }

    private Pending claim(String wireId, Pending expected) {
        synchronized (pending) {
            Pending call = pending.get(wireId);
            if (call == null || (expected != null && call != expected)) {
                return null;
            }
            pending.remove(wireId);
            call.result().disableCancellation();
            return call;
        }
    }

    private void finish(String wireId, Pending call, JsonElement value, Throwable failure) {
        Throwable cause = failure instanceof java.util.concurrent.CompletionException && failure.getCause() != null
                ? failure.getCause() : failure;
        if (cause instanceof TimeoutException) {
            timeoutPending(wireId, call);
            return;
        }
        if (claim(wireId, call) == null) {
            return;
        }
        if (failure != null) {
            call.result().completeExceptionally(cause);
        } else {
            call.result().complete(value);
        }
    }

    private void failAll(ToolException failure) {
        List<Pending> abandoned;
        synchronized (pending) {
            abandoned = List.copyOf(pending.values());
            pending.clear();
            connectionEpoch = UUID.randomUUID().toString();
        }
        abandoned.forEach(call -> {
            call.result().disableCancellation();
            call.response().completeExceptionally(failure);
            call.result().completeExceptionally(failure);
        });
    }
}
