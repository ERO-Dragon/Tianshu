package com.rheinmetal.tianshu.api.tool;

import com.google.gson.JsonArray;
import com.rheinmetal.tianshu.api.capability.CapabilityCatalog;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * The server half of the tool channel, independent of the loader and the packet shape.
 *
 * <p>Adapters only decode a packet, build a {@link ToolCaller} from the real player and send the returned reply
 * back; parsing, permission, throttling, execution, the envelope and idempotency live here once instead of in 40
 * near-identical handlers.</p>
 *
 * <p>Within one connection, the dispatcher coalesces duplicate in-flight requests and replays recently cached
 * answers by {@code (caller identity, requestId)}. Expiry and eviction both end this guarantee.</p>
 */
public final class ServerToolDispatch {

    private static final long REPLAY_WINDOW_NANOS = 120_000_000_000L;
    private static final int MAX_CACHED_REPLIES = 512;
    private static final int MAX_IN_FLIGHT_PER_CALLER = ToolConcurrency.MAX_IN_FLIGHT_PER_CALLER;
    /** Reserved id understood by the dispatcher itself; it is not a registered tool. */
    public static final String CANCEL_TOOL_ID = ReservedToolCalls.CANCEL_ID;
    /** Reserved id understood by the dispatcher itself: returns the server catalogue for the calling player. */
    public static final String CATALOG_TOOL_ID = ReservedToolCalls.CATALOG_ID;

    /** The payload is the tool result on success, or an optional report or unconfirmed marker on failure. */
    public record Reply(String requestId, boolean ok, String valueJson, String errorCode, String message) {

        static Reply of(String requestId, boolean ok, String valueJson, String errorCode, String message) {
            ToolWireLimits.Fitted fitted = ToolWireLimits.fitResult(ok, valueJson, errorCode, message);
            return new Reply(ToolWireLimits.clamp(requestId, ToolWireLimits.MAX_REQUEST_ID), fitted.ok(),
                    fitted.valueJson(), fitted.errorCode(), fitted.message());
        }

        static Reply failure(String requestId, ToolError code, String message) {
            return of(requestId, false, "", code.name(), message);
        }

        static Reply unconfirmed(String requestId, String code, String message) {
            JsonObject marker = new JsonObject();
            marker.addProperty("unconfirmed", true);
            return of(requestId, false, marker.toString(), code, message);
        }
    }

    private record Cached(Reply reply, long nanos) {
    }

    private record Request(ToolCaller.Identity owner, String id) {
    }

    private static final class InFlight {
        final CancellationToken token = new CancellationToken();
        final CompletableFuture<Reply> result = new CompletableFuture<>();
    }

    private static final LinkedHashMap<Request, Cached> COMPLETED = new LinkedHashMap<>();
    private static final Map<ToolCaller.Identity, Map<String, InFlight>> IN_FLIGHT = new HashMap<>();

    private ServerToolDispatch() {
    }

    public static CompletableFuture<Reply> respond(ToolCaller caller, String requestId, String toolId,
                                                   String argsJson) {
        if (CANCEL_TOOL_ID.equals(toolId) || ReservedToolCalls.REQUEST_STOP.toString().equals(toolId)) {
            return CompletableFuture.completedFuture(cancelReply(caller, requestId, argsJson, CANCEL_TOOL_ID.equals(toolId)));
        }
        if (CATALOG_TOOL_ID.equals(toolId)) {
            return CompletableFuture.completedFuture(catalogReply(caller, requestId));
        }
        Request key = new Request(caller.identity(), requestId);
        InFlight call;
        synchronized (IN_FLIGHT) {
            Reply replay = completed(key);
            if (replay != null) {
                return CompletableFuture.completedFuture(replay);
            }
            var calls = IN_FLIGHT.computeIfAbsent(key.owner(), ignored -> new HashMap<>());
            InFlight running = calls.get(requestId);
            if (running != null) {
                return running.result;
            }
            if (calls.size() >= MAX_IN_FLIGHT_PER_CALLER) {
                return CompletableFuture.completedFuture(
                        Reply.failure(requestId, ToolError.BUSY, "too many calls in flight"));
            }
            call = new InFlight();
            calls.put(requestId, call);
        }
        execute(caller, requestId, toolId, argsJson, call.token).whenComplete((reply, failure) -> {
            Reply answer = failure == null ? reply : Reply.failure(requestId, ToolError.FAILED, describe(failure));
            synchronized (IN_FLIGHT) {
                if (!finish(key, call, answer)) {
                    return;
                }
            }
            call.result.complete(answer);
        });
        return call.result;
    }

    /** Under the request lock, publish one terminal answer and release its quota together. */
    private static boolean finish(Request key, InFlight call, Reply reply) {
        var calls = IN_FLIGHT.get(key.owner());
        if (calls == null || !calls.remove(key.id(), call)) {
            return false;
        }
        if (calls.isEmpty()) {
            IN_FLIGHT.remove(key.owner());
        }
        COMPLETED.put(key, new Cached(reply, System.nanoTime()));
        if (COMPLETED.size() > MAX_CACHED_REPLIES) {
            COMPLETED.remove(COMPLETED.keySet().iterator().next());
        }
        return true;
    }

    private static boolean cancel(Request key, boolean abandon) {
        Reply reply;
        InFlight call;
        synchronized (IN_FLIGHT) {
            var calls = IN_FLIGHT.get(key.owner());
            call = calls == null ? null : calls.get(key.id());
            if (call == null) {
                return false;
            }
            call.token.cancel();
            if (!abandon) {
                return true;
            }
            reply = Reply.unconfirmed(key.id(), ToolError.CANCELLED.name(), "the call was cancelled before the action replied");
            finish(key, call, reply);
        }
        call.result.complete(reply);
        return true;
    }

    private static Reply catalogReply(ToolCaller caller, String requestId) {
        JsonArray ids = new JsonArray();
        // The switch travels with the entry: a caller that only sees ids cannot tell an offered tool from a disabled one.
        CapabilityCatalog.serverTools(caller).forEach(tool -> {
            JsonObject entry = new JsonObject();
            entry.addProperty("id", tool.toolId());
            entry.addProperty("enabled", tool.enabled());
            ids.add(entry);
        });
        JsonObject result = new JsonObject();
        result.add("tools", ids);
        return Reply.of(requestId, true, result.toString(), "", "");
    }

    private static Reply cancelReply(ToolCaller caller, String requestId, String argsJson, boolean abandon) {
        JsonElement args;
        try {
            args = JsonParser.parseString(argsJson == null ? "{}" : argsJson);
        } catch (RuntimeException malformed) {
            return Reply.failure(requestId, ToolError.INVALID_ARGS, "malformed cancel arguments");
        }
        JsonElement target = args.isJsonObject() ? args.getAsJsonObject().get("requestId") : null;
        if (target == null || !target.isJsonPrimitive() || !target.getAsJsonPrimitive().isString()) {
            return Reply.failure(requestId, ToolError.INVALID_ARGS, "cancel needs a requestId");
        }
        boolean cancelled = cancel(new Request(caller.identity(), target.getAsString()), abandon);
        JsonObject result = new JsonObject();
        result.addProperty("cancelled", cancelled);
        return Reply.of(requestId, true, result.toString(), "", "");
    }

    /** End this server's requests before another world can use the dispatcher. */
    public static void clear() {
        abandon(owner -> true);
    }

    /** Disconnect the player's own requests and requests made by modules acting for that connection. */
    public static void disconnected(String playerId) {
        if (playerId == null) return;
        abandon(owner -> playerId.equals(owner.actingFor())
                || (owner.kind() == ToolCaller.Kind.PLAYER && playerId.equals(owner.id())));
    }

    private static void abandon(java.util.function.Predicate<ToolCaller.Identity> matches) {
        var abandoned = new ArrayList<InFlight>();
        synchronized (IN_FLIGHT) {
            IN_FLIGHT.entrySet().removeIf(entry -> {
                if (!matches.test(entry.getKey())) return false;
                abandoned.addAll(entry.getValue().values());
                return true;
            });
            abandoned.forEach(call -> call.token.cancel());
            COMPLETED.keySet().removeIf(key -> matches.test(key.owner()));
        }
        abandoned.forEach(call -> call.result.cancel(false));
    }

    private static CompletableFuture<Reply> execute(ToolCaller caller, String requestId, String toolId,
                                                    String argsJson, CancellationToken token) {
        ToolId id;
        try {
            id = ToolId.parse(toolId);
        } catch (RuntimeException malformed) {
            return CompletableFuture.completedFuture(
                    Reply.failure(requestId, ToolError.UNKNOWN_TOOL, "malformed tool id"));
        }
        JsonElement args;
        try {
            args = JsonParser.parseString(argsJson == null ? "{}" : argsJson);
        } catch (RuntimeException malformed) {
            return CompletableFuture.completedFuture(
                    Reply.failure(requestId, ToolError.INVALID_ARGS, "malformed arguments"));
        }
        try {
            return TianshuTools.callJson(id, args, caller, ToolSide.SERVER, token)
                    .handle((envelope, failure) -> failure == null
                            ? fromEnvelope(requestId, envelope)
                            : Reply.failure(requestId, ToolError.FAILED, describe(failure)));
        } catch (RuntimeException failure) {
            return CompletableFuture.completedFuture(Reply.failure(requestId, ToolError.FAILED, describe(failure)));
        }
    }

    private static Reply fromEnvelope(String requestId, JsonObject envelope) {
        if (envelope == null) {
            return Reply.failure(requestId, ToolError.FAILED, "the tool produced no answer");
        }
        if (envelope.has("ok") && envelope.get("ok").getAsBoolean()) {
            JsonElement result = envelope.get("result");
            return Reply.of(requestId, true, result == null ? "null" : result.toString(), "", "");
        }
        String code = envelope.has("code") ? envelope.get("code").getAsString() : ToolError.FAILED.name();
        String message = firstLine(envelope.has("message") ? envelope.get("message").getAsString() : code);
        if (TianshuTools.isUnconfirmed(envelope)) {
            return Reply.unconfirmed(requestId, code, message);
        }
        JsonElement report = envelope.get("report");
        return Reply.of(requestId, false, report == null ? "" : report.toString(), code, message);
    }

    private static String firstLine(String message) {
        if (message == null) {
            return "";
        }
        String line = message.split("\n", 2)[0];
        return ToolWireLimits.clamp(line, 200);
    }

    /** One line, no stack: the model and the client only need to know what class of failure it was. */
    private static String describe(Throwable failure) {
        Throwable cause = failure;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        String message = cause.getMessage();
        if (message == null || message.isBlank()) {
            return cause.getClass().getSimpleName();
        }
        String firstLine = message.split("\n", 2)[0];
        return cause.getClass().getSimpleName() + ": " + ToolWireLimits.clamp(firstLine, 200);
    }

    private static Reply completed(Request key) {
        Cached cached = COMPLETED.get(key);
        if (cached == null) {
            return null;
        }
        if (System.nanoTime() - cached.nanos() > REPLAY_WINDOW_NANOS) {
            COMPLETED.remove(key, cached);
            return null;
        }
        return cached.reply();
    }
}
