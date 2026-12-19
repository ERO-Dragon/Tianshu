package com.rheinmetal.tianshu.api.tool;

import com.rheinmetal.tianshu.api.entity.BodyFailure;
import com.rheinmetal.tianshu.api.game.ActionReport;
import com.google.gson.Gson;
import com.rheinmetal.tianshu.api.assembly.TianshuRuntimePorts;
import com.rheinmetal.tianshu.api.capability.CapabilityAccess;
import com.rheinmetal.tianshu.api.capability.CapabilityCatalog;
import com.rheinmetal.tianshu.api.capability.CapabilitySharing;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;

import java.lang.reflect.Type;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * The process-wide tool registry: one place where the kernel, feature modules and third-party mods publish a
 * capability, and one place where the conversation agent or another mod looks it up.
 *
 * <p>Registration does not grant permission. The policy attached to a tool decides its default state, and the
 * category decides the policy ({@link ToolPolicy#forCategory}): local and server reads are on by default, server
 * writes are off until an operator enables them.</p>
 *
 * <p>Two ways in. A mod holds a {@link ToolHandle} (typed Java objects, no JSON) and calls it; the agent asks for
 * {@link #callJson}. Both go through the same checks and the same implementation. Server-side tools run directly
 * on the server and travel over the installed {@link ServerToolChannel} from the client; with no channel the call
 * fails fast with {@link ToolError#UNSUPPORTED_SIDE} instead of waiting for a component that is not there.</p>
 */
public final class TianshuTools {

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private static volatile ServerToolChannel serverChannel;

    private static final ToolRateLimiter RATE_LIMITER = new ToolRateLimiter();

    private TianshuTools() {
    }

    /** Publishes a tool. A second tool with the same id is a programming error, not a silent replacement. */
    public static void register(TianshuTool<?, ?> tool) {
        register(tool, tool.id().namespace(), CapabilitySharing.NONE);
    }

    public static void register(TianshuTool<?, ?> tool, String provider, CapabilitySharing sharing) {
        if (provider == null || provider.isBlank()) {
            throw new IllegalArgumentException("a tool needs a provider id");
        }
        CapabilityCatalog.publishTool(tool, provider.strip(), Objects.requireNonNull(sharing, "sharing"));
    }

    public static void registerBuiltin(TianshuTool<?, ?> tool) {
        register(tool, CapabilitySharing.BASE_PROVIDER, CapabilitySharing.ALL);
    }

    public static void unregister(ToolId id) {
        if (CapabilityCatalog.removeTool(id, null)) {
            RATE_LIMITER.forget(id);
        }
    }

    /** Removes this registration only, even if a module has since installed a replacement. */
    public static void unregister(TianshuTool<?, ?> tool) {
        if (CapabilityCatalog.removeTool(tool.id(), tool)) {
            RATE_LIMITER.forget(tool.id());
        }
    }

    /** Installs the client-to-server bridge. Called by the platform when the server component is present. */
    public static void installServerChannel(ServerToolChannel channel) {
        serverChannel = Objects.requireNonNull(channel, "channel");
    }

    /** Removes the bridge; server-side tools become unavailable on this side again. */
    public static void uninstallServerChannel() {
        serverChannel = null;
    }

    public static boolean serverAvailable() {
        ServerToolChannel channel = serverChannel;
        return channel != null && channel.available();
    }

    /** Turns one tool on or off, overriding its category default. */
    public static void setEnabled(ToolId id, boolean enabled) {
        if (find(id) == null) {
            throw new IllegalArgumentException("cannot change the state of an unknown tool: " + id);
        }
        CapabilityCatalog.setToolEnabled(id, enabled);
    }

    /** Clears the override, returning the tool to its category default. */
    public static void clearEnabledOverride(ToolId id) {
        TianshuTool<?, ?> tool = find(id);
        if (tool != null) {
            CapabilityCatalog.setToolEnabled(id, tool.policy().enabledByDefault());
        }
    }

    public static boolean isEnabled(ToolId id) {
        var registered = CapabilityCatalog.registeredTool(id);
        return registered != null && registered.enabled();
    }

    /**
     * Tools visible to {@code caller} on {@code side}, sorted by id.
     *
     * <p>The list includes disabled tools ({@link ToolSpec#enabled()} is false) so the agent can explain that a
     * capability exists but is switched off; it excludes tools the caller may never use and server tools that
     * cannot be reached from this side.</p>
     */
    public static List<ToolSpec> catalog(ToolCaller caller, ToolSide side) {
        return CapabilityCatalog.view(caller, side).tools();
    }

    public static List<ToolSpec> catalog(ToolCaller caller) {
        return catalog(caller, ToolSide.CLIENT);
    }

    /**
     * A typed view of one tool. The class arguments must agree with what the tool declared; a mismatch is
     * reported by the call rather than producing a half-deserialized object.
     */
    public static <A, R> ToolHandle<A, R> handle(ToolId id, Class<A> argsType, Class<R> resultType) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(argsType, "argsType");
        Objects.requireNonNull(resultType, "resultType");
        return new Handle<>(id, argsType, resultType);
    }

    /**
     * Runs a tool with JSON arguments and returns the envelope the agent consumes:
     * {@code {"ok":true,"result":...}} or {@code {"ok":false,"code":"...","message":"..."}}.
     *
     * <p>Errors are values here, not exceptions: a model reasons about a structured failure better than about a
     * dropped future.</p>
     */
    public static CompletableFuture<JsonObject> callJson(ToolId id, JsonElement args, ToolCaller caller) {
        return callJson(id, args, caller, ToolSide.CLIENT);
    }

    public static CompletableFuture<JsonObject> callJson(ToolId id, JsonElement args, ToolCaller caller,
                                                         ToolSide side) {
        return callJson(id, args, caller, side, CancellationSignal.NEVER);
    }

    public static CompletableFuture<JsonObject> callJson(ToolId id, JsonElement args, ToolCaller caller,
                                                         ToolSide side, CancellationSignal cancellation) {
        return callJson(id, args, caller, side, cancellation, null);
    }

    /**
     * The same, as one node of a larger run.
     *
     * <p>The budget travels with the call so a node that is itself a workflow keeps spending the run's remaining steps
     * instead of starting a fresh account. A null budget means "not part of a run".</p>
     */
    public static CompletableFuture<JsonObject> callJson(ToolId id, JsonElement args, ToolCaller caller,
                                                         ToolSide side, CancellationSignal cancellation,
                                                         RunBudget budget) {
        return callJson(id, null, args, caller, side, cancellation, budget);
    }

    /** Invokes the registration whose metadata the catalogue checked, even if the id is concurrently replaced. */
    public static CompletableFuture<JsonObject> callRegisteredJson(TianshuTool<?, ?> expected, JsonElement args,
                                                                   ToolCaller caller, ToolSide side,
                                                                   CancellationSignal cancellation, RunBudget budget) {
        return callJson(expected.id(), expected, args, caller, side, cancellation, budget);
    }

    private static CompletableFuture<JsonObject> callJson(ToolId id, TianshuTool<?, ?> expected, JsonElement args,
                                                           ToolCaller caller, ToolSide side,
                                                           CancellationSignal cancellation, RunBudget budget) {
        long started = System.nanoTime();
        try {
            TianshuTool<?, ?> tool = requireUsable(id, caller, side);
            if (expected != null && expected != tool) {
                throw new ToolException(ToolError.UNAVAILABLE, "tool registration changed: " + id);
            }
            JsonElement safeArgs = tool.normalizeArgs(args == null ? new JsonObject() : args);
            List<String> schemaErrors = ToolArgumentValidator.validate(tool.argsSchema(), safeArgs);
            if (!schemaErrors.isEmpty()) {
                return CompletableFuture.completedFuture(withMetadata(errorEnvelope(ToolError.INVALID_ARGS,
                        "invalid arguments for " + id + ": " + String.join("; ", schemaErrors)), started));
            }
            return executeJson(tool, safeArgs, caller, side, cancellation, budget)
                    .thenApply(envelope -> withMetadata(envelope, started));
        } catch (ToolException failure) {
            return CompletableFuture.completedFuture(withMetadata(failureEnvelope(failure), started));
        }
    }

    /** Timing and payload size travel with the envelope so an orchestrator can budget without parsing the result. */
    private static JsonObject withMetadata(JsonObject envelope, long startedNanos) {
        JsonObject safe = envelope == null
                ? errorEnvelope(ToolError.FAILED, "the tool produced no answer") : envelope;
        safe.addProperty("durationMs", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos));
        if (safe.has("ok") && safe.get("ok").getAsBoolean()) {
            JsonElement result = safe.get("result");
            int bytes = result == null ? 0 : result.toString().getBytes(StandardCharsets.UTF_8).length;
            safe.addProperty("bytes", bytes);
        }
        return safe;
    }

    /** Correlates a server call with its handle, including when the outcome is unknown. */
    private static JsonObject withRequestId(JsonObject envelope, String requestId) {
        if (requestId != null && !requestId.isBlank()) {
            envelope.addProperty("requestId", requestId);
        }
        return envelope;
    }

    private static CompletableFuture<JsonObject> executeJson(TianshuTool<?, ?> tool, JsonElement args,
                                                             ToolCaller caller, ToolSide side,
                                                             CancellationSignal cancellation, RunBudget budget) {
        ToolContext context = new ToolContext(caller, side, cancellation, budget);
        context.cancellation().throwIfCancelled();
        CompletableFuture<JsonObject> result;
        if (tool.executionSide() == ToolSide.SERVER && side == ToolSide.CLIENT) {
            result = callOverChannel(tool.id(), args, context, tool.policy().timeoutMillis())
                    .handle((value, failure) -> failure == null
                            ? successEnvelope(value)
                            : failureEnvelope(failure));
        } else {
            Object typedArgs;
            try {
                typedArgs = GSON.fromJson(args, tool.argsType());
            } catch (JsonParseException invalid) {
                throw new ToolException(ToolError.INVALID_ARGS, "arguments do not match " + tool.id(), invalid);
            }
            result = invokeRaw(tool, context, typedArgs)
                    .handle((value, failure) -> failure == null
                            ? successEnvelope(GSON.toJsonTree(value))
                            : failureEnvelope(failure));
        }
        return auditIfWrite(tool, args == null ? "{}" : args.toString(), caller, side, result);
    }

    /** Writes are audited after they ran; a call refused earlier never reaches this point. */
    private static CompletableFuture<JsonObject> auditIfWrite(TianshuTool<?, ?> tool, String args,
                                                              ToolCaller caller, ToolSide side,
                                                              CompletableFuture<JsonObject> result) {
        if (tool.category() != ToolCategory.SERVER_WRITE || side != ToolSide.SERVER) {
            return result;
        }
        return result.whenComplete((envelope, failure) -> {
            boolean ok = failure == null && envelope != null && envelope.has("ok")
                    && envelope.get("ok").getAsBoolean();
            ToolAudits.write(caller, tool, args, ok);
        });
    }

    /** A JSON call with a handle for requesting cancellation while the call is in flight. */
    public static ToolCallHandle callHandled(ToolId id, JsonElement args, ToolCaller caller, ToolSide side) {
        return callHandled(id, args, caller, side, null);
    }

    /**
     * The same call, with the request id chosen by the caller.
     *
     * <p>The server deduplicates a {@code (caller, requestId)} pair while the request is running or its reply
     * is cached on this connection. Reusing an id after eviction or reconnection executes the operation again.
     * The envelope echoes the request id even on failure.</p>
     *
     * @param requestId the id to present, or {@code null}/blank to mint a new one
     */
    public static ToolCallHandle callHandled(ToolId id, JsonElement args, ToolCaller caller, ToolSide side,
                                             String requestId) {
        long started = System.nanoTime();
        try {
            TianshuTool<?, ?> tool = requireUsable(id, caller, side);
            JsonElement safeArgs = tool.normalizeArgs(args == null ? new JsonObject() : args);
            List<String> schemaErrors = ToolArgumentValidator.validate(tool.argsSchema(), safeArgs);
            if (!schemaErrors.isEmpty()) {
                return new CallResult("", CompletableFuture.completedFuture(withMetadata(
                        errorEnvelope(ToolError.INVALID_ARGS,
                                "invalid arguments for " + id + ": " + String.join("; ", schemaErrors)), started)));
            }
            if (tool.executionSide() == ToolSide.SERVER && side == ToolSide.CLIENT) {
                ServerToolChannel channel = serverChannel;
                if (channel == null) {
                    return new CallResult("", CompletableFuture.completedFuture(withMetadata(errorEnvelope(
                            ToolError.UNSUPPORTED_SIDE, "tool " + id + " needs the server component"), started)));
                }
                String effectiveRequestId = requestId == null || requestId.isBlank()
                        ? "tool-" + UUID.randomUUID()
                        : requestId.trim();
                long timeoutMillis = tool.policy().timeoutMillis();
                var channelCall = channel.startCall(effectiveRequestId, id, safeArgs, caller, timeoutMillis,
                        CancellationSignal.NEVER);
                var pending = channelCall.result();
                var bounded = pending.copy().orTimeout(timeoutMillis, TimeUnit.MILLISECONDS);
                var result = new CompletableFuture<JsonObject>();
                bounded.whenComplete((value, failure) -> {
                    if (isTimeout(failure)) {
                        channelCall.timeout();
                    }
                    result.complete(withRequestId(withMetadata(failure == null
                                    ? successEnvelope(value)
                                    : failureEnvelope(translate(failure, id)), started), effectiveRequestId));
                });
                return new CallResult(effectiveRequestId, result,
                        tool.policy().cancelable() ? channelCall::requestStopStatus : null, channelCall::cancel);
            }
            CancellationToken stop = tool.policy().cancelable() ? new CancellationToken() : null;
            var result = executeJson(tool, safeArgs, caller, side, stop, null)
                    .thenApply(envelope -> withMetadata(envelope, started));
            Supplier<StopRequestStatus> request = stop == null ? null : () -> {
                if (result.isDone()) {
                    return StopRequestStatus.ALREADY_FINISHED;
                }
                if (stop.cancel()) {
                    return StopRequestStatus.ACCEPTED;
                }
                return result.isDone() ? StopRequestStatus.ALREADY_FINISHED : StopRequestStatus.ALREADY_REQUESTED;
            };
            return new CallResult("", result, request, stop == null ? null : stop::cancel);
        } catch (ToolException failure) {
            return new CallResult("", CompletableFuture.completedFuture(withMetadata(failureEnvelope(failure), started)));
        }
    }

    /** Cancels an in-flight server call by its id. Best effort, as documented on {@link ToolCallHandle#cancel}. */
    public static boolean cancel(String requestId, ToolCaller caller) {
        ServerToolChannel channel = serverChannel;
        return requestId != null && channel != null && channel.cancel(requestId, caller);
    }

    private record CallResult(String requestId, CompletableFuture<JsonObject> result,
                              Supplier<StopRequestStatus> stopAction, BooleanSupplier cancelCall)
            implements ToolCallHandle {
        private CallResult(String requestId, CompletableFuture<JsonObject> result) {
            this(requestId, result, null, null);
        }

        @Override
        public boolean requestStop() {
            return requestStopStatus() == StopRequestStatus.ACCEPTED;
        }

        @Override
        public StopRequestStatus requestStopStatus() {
            if (result.isDone()) {
                return StopRequestStatus.ALREADY_FINISHED;
            }
            return stopAction == null ? StopRequestStatus.UNSUPPORTED : stopAction.get();
        }

        @Override
        public boolean cancel() {
            return cancelCall != null && !result.isDone() && cancelCall.getAsBoolean();
        }
    }

    /** The registered tool, or {@code null}. Read-only view for diagnostics. */
    public static TianshuTool<?, ?> find(ToolId id) {
        var registered = CapabilityCatalog.registeredTool(id);
        return registered == null ? null : registered.tool();
    }

    private static final class Handle<A, R> implements ToolHandle<A, R> {
        private final ToolId id;
        private final Class<A> argsType;
        private final Class<R> resultType;

        private Handle(ToolId id, Class<A> argsType, Class<R> resultType) {
            this.id = id;
            this.argsType = argsType;
            this.resultType = resultType;
        }

        @Override
        public ToolId id() {
            return id;
        }

        @Override
        public CompletableFuture<R> call(A args, ToolCaller caller, ToolSide side) {
            TianshuTool<?, ?> tool;
            try {
                tool = requireUsable(id, caller, side);
            } catch (ToolException failure) {
                return CompletableFuture.failedFuture(failure);
            }
            if (!accepts(tool.argsType(), argsType)) {
                return CompletableFuture.failedFuture(new ToolException(ToolError.FAILED,
                        "tool " + id + " declares arguments " + tool.argsType().getTypeName()
                                + ", this handle was built for " + argsType.getName()));
            }
            if (!accepts(tool.resultType(), resultType)) {
                return CompletableFuture.failedFuture(new ToolException(ToolError.FAILED,
                        "tool " + id + " declares result " + tool.resultType().getTypeName()
                                + ", this handle was built for " + resultType.getName()));
            }
            return executeTyped(tool, args, caller, side);
        }

        private static boolean accepts(Type declared, Class<?> requested) {
            if (declared instanceof Class<?> concrete) {
                return concrete.isAssignableFrom(requested);
            }
            return true;
        }
    }

    private static <A, R> CompletableFuture<R> executeTyped(TianshuTool<?, ?> tool, A args, ToolCaller caller,
                                                            ToolSide side) {
        ToolContext context = new ToolContext(caller, side);
        CompletableFuture<R> result;
        if (tool.executionSide() == ToolSide.SERVER && side == ToolSide.CLIENT) {
            result = callOverChannel(tool.id(), toJson(args), context, tool.policy().timeoutMillis())
                    .thenApply(value -> GSON.fromJson(value, tool.resultType()));
        } else {
            result = invokeRaw(tool, context, args);
        }
        if (tool.category() != ToolCategory.SERVER_WRITE || side != ToolSide.SERVER) {
            return result;
        }
        String shown = args == null ? "{}" : GSON.toJson(args);
        return result.whenComplete((value, failure) ->
                ToolAudits.write(caller, tool, shown, failure == null));
    }

    private static TianshuTool<?, ?> requireUsable(ToolId id, ToolCaller caller, ToolSide side) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(caller, "caller");
        Objects.requireNonNull(side, "side");
        var registered = CapabilityCatalog.registeredTool(id);
        if (registered == null || !CapabilityAccess.visibleTo(registered.descriptor(), caller)) {
            throw new ToolException(ToolError.UNKNOWN_TOOL, "no tool named " + id + " on this side");
        }
        var tool = registered.tool();
        if (!registered.enabled()) {
            throw new ToolException(ToolError.DISABLED, "tool " + id + " is switched off");
        }
        if (tool.policy().permission() == ToolPermission.OPERATOR && !caller.operator()) {
            throw new ToolException(ToolError.NO_PERMISSION, "tool " + id + " needs an operator");
        }
        var required = tool.requiredAutonomy();
        if (required instanceof BodyAutonomy body && side == ToolSide.SERVER
                && !ServerBodyAutonomyCeiling.current().permits(body)) {
            throw BodyFailure.AUTONOMY_DENIED.exception();
        }
        if (required instanceof ToolAutonomy player) {
            ToolAutonomy allowed = autonomyFor(side, caller);
            if (!allowed.permits(player)) {
                throw new ToolException(ToolError.NO_PERMISSION,
                        "tool " + id + " needs " + player + " autonomy; "
                                + (side == ToolSide.SERVER ? "this server allows " : "this caller allows ") + allowed);
            }
        }
        requireWithinRateLimit(tool, caller);
        if (tool.executionSide() == ToolSide.SERVER && side == ToolSide.CLIENT && !serverAvailable()) {
            throw new ToolException(ToolError.UNSUPPORTED_SIDE,
                    "tool " + id + " needs the Tianshu server component");
        }
        return tool;
    }

    /** Only player-driven calls are throttled: the agent and other mods are trusted peers, not a network surface. */
    private static void requireWithinRateLimit(TianshuTool<?, ?> tool, ToolCaller caller) {
        if (caller.kind() != ToolCaller.Kind.PLAYER && caller.kind() != ToolCaller.Kind.BODY) {
            return;
        }
        if (!RATE_LIMITER.allow(tool.id(), tool.category(), caller)) {
            throw new ToolException(ToolError.RATE_LIMITED, "too many calls to " + tool.id());
        }
    }

    /** Drops the throttling state; used by tests and when a caller identity goes away. */
    public static void clearRateLimits() {
        RATE_LIMITER.clear();
    }

    public static void clearRateLimits(String callerId) {
        RATE_LIMITER.clearCaller(callerId);
    }

    private static CompletableFuture<JsonElement> callOverChannel(ToolId id, JsonElement args, ToolContext context,
                                                                  long timeoutMillis) {
        ServerToolChannel channel = serverChannel;
        if (channel == null) {
            return CompletableFuture.failedFuture(
                    new ToolException(ToolError.UNSUPPORTED_SIDE, "tool " + id + " needs the server component"));
        }
        JsonElement safeArgs = args == null ? new JsonObject() : args;
        String requestId = "tool-" + UUID.randomUUID();
        var channelCall = channel.startCall(requestId, id, safeArgs, context.caller(), timeoutMillis,
                context.cancellation());
        return channelCall.result().copy().orTimeout(timeoutMillis, TimeUnit.MILLISECONDS)
                .exceptionallyCompose(failure -> {
                    if (isTimeout(failure)) {
                        channelCall.timeout();
                    }
                    return CompletableFuture.failedFuture(translate(failure, id));
                });
    }

    @SuppressWarnings("unchecked")
    private static <A, R> CompletableFuture<R> invokeRaw(TianshuTool<?, ?> tool, ToolContext context, Object args) {
        TianshuTool<A, R> typed = (TianshuTool<A, R>) tool;
        long started = System.nanoTime();
        long budget;
        CompletableFuture<R> future;
        try {
            budget = TimeUnit.MILLISECONDS.toNanos(tool.policy().timeoutMillis());
            ToolContext bounded = context.withCancellation(
                    () -> context.cancellation().isCancelled() || System.nanoTime() - started >= budget);
            future = typed.invoke(bounded, (A) args);
        } catch (ToolException rejected) {
            // A tool may refuse before any future exists — argument and range checks run synchronously. Its code has to
            // survive that boundary: flattening it into FAILED told a model "the tool broke" when it had said
            // "the arguments are wrong", which is the one distinction it can act on.
            return CompletableFuture.failedFuture(rejected);
        } catch (RuntimeException thrown) {
            return CompletableFuture.failedFuture(translate(thrown, tool.id()));
        }
        if (future == null) {
            return CompletableFuture.failedFuture(
                    new ToolException(ToolError.FAILED, "tool " + tool.id() + " returned no future"));
        }
        long remaining = budget - (System.nanoTime() - started);
        // Only bound our wait. The provider owns the future and may still need to finish its cleanup.
        return future.copy().orTimeout(Math.max(0, remaining), TimeUnit.NANOSECONDS)
                .thenApply(value -> {
                    if (System.nanoTime() - started >= budget) {
                        throw translate(new TimeoutException(), tool.id());
                    }
                    return value;
                })
                .exceptionallyCompose(failure -> CompletableFuture.failedFuture(translate(failure, tool.id())));
    }

    private static ToolException translate(Throwable failure, ToolId id) {
        Throwable cause = unwrap(failure);
        if (cause instanceof ToolException toolFailure) {
            return toolFailure;
        }
        if (cause instanceof CancellationException) {
            return ToolException.unconfirmed(ToolError.CANCELLED, "the call was cancelled before the action replied");
        }
        if (cause instanceof TimeoutException) {
            // The caller gave up, not the action: nothing here says the work stopped.
            return ToolException.unconfirmed(ToolError.TIMEOUT, "tool " + id
                    + " did not answer in time. The action may still be running. Check its state before retrying.");
        }
        return new ToolException(ToolError.FAILED, "tool " + id + " failed: " + cause, cause);
    }

    private static boolean isTimeout(Throwable failure) {
        return unwrap(failure) instanceof TimeoutException;
    }

    private static Throwable unwrap(Throwable failure) {
        Throwable cause = failure;
        while ((cause instanceof CompletionException || cause instanceof java.util.concurrent.ExecutionException)
                && cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause;
    }

    private static JsonElement toJson(Object args) {
        return args == null ? new JsonObject() : GSON.toJsonTree(args);
    }

    private static JsonObject successEnvelope(JsonElement result) {
        JsonObject envelope = new JsonObject();
        envelope.addProperty("ok", true);
        envelope.add("result", result == null ? new JsonObject() : result);
        return envelope;
    }

    /** True when a failure envelope or its wire payload explicitly marks the outcome as unknown. */
    public static boolean isUnconfirmed(JsonElement value) {
        if (value == null || !value.isJsonObject()) {
            return false;
        }
        JsonElement flag = value.getAsJsonObject().get("unconfirmed");
        return flag != null && flag.isJsonPrimitive() && flag.getAsJsonPrimitive().isBoolean() && flag.getAsBoolean();
    }

    /** Reads the optional report on a tool reply. An incompatible report must not hide the original error. */
    public static ActionReport readActionReport(JsonElement value) {
        if (value == null || !value.isJsonObject()) {
            return null;
        }
        JsonObject fields = value.getAsJsonObject();
        if (!fields.has("subject") || !fields.has("outcome")) {
            return null;
        }
        try {
            ActionReport report = GSON.fromJson(fields, ActionReport.class);
            // Unknown enum values deserialize as null and the record supplies defaults. Do not invent an outcome.
            if (!report.subject().name().equals(fields.get("subject").getAsString())
                    || !report.outcome().name().equals(fields.get("outcome").getAsString())) {
                return null;
            }
            return report;
        } catch (RuntimeException malformed) {
            return null;
        }
    }

    /** Uses the same typed failure protocol for registered tools and direct capability handlers. */
    public static JsonObject failureEnvelope(Throwable failure) {
        Throwable cause = unwrap(failure);
        if (cause instanceof ToolException typed) {
            JsonObject envelope = errorEnvelope(typed.code(),
                    Objects.requireNonNullElse(typed.wireMessage(), typed.toString()));
            if (typed.report() != null) {
                // The failure travels with the state it left behind; a caller that only gets the reason has to go and
                // look, which is the round trip this whole report exists to remove.
                envelope.add("report", GSON.toJsonTree(typed.report()));
            }
            if (typed.unconfirmed()) {
                envelope.addProperty("unconfirmed", true);
            }
            return envelope;
        }
        if (cause instanceof TimeoutException) {
            return failureEnvelope(ToolException.unconfirmed(ToolError.TIMEOUT,
                    "the capability did not answer in time"));
        }
        if (cause instanceof CancellationException) {
            return failureEnvelope(ToolException.unconfirmed(ToolError.CANCELLED,
                    "the capability was cancelled before it replied"));
        }
        String message = cause.getMessage() == null ? cause.toString() : cause.getMessage();
        return errorEnvelope(ToolError.FAILED, message);
    }

    private static JsonObject errorEnvelope(ToolError code, String message) {
        JsonObject envelope = new JsonObject();
        envelope.addProperty("ok", false);
        envelope.addProperty("code", code.name());
        envelope.addProperty("message", message);
        return envelope;
    }

    /**
     * The tier that governs one call.
     *
     * <p>Client-side execution is bounded by the caller's own tier: that is where a module decides how far its agent
     * may go, and two modules in one process may decide differently. Server-side execution is bounded by
     * {@link ServerAutonomyCeiling} instead, because the server cannot see which module asked and must not accept a
     * claim it cannot verify.</p>
     */
    public static ToolAutonomy autonomyFor(ToolSide side, ToolCaller caller) {
        return side == ToolSide.SERVER ? serverAutonomyCeiling() : caller.autonomy();
    }

    /**
     * The server's ceiling, or {@link ToolAutonomy#FULL} when the host published none.
     *
     * <p>Absence means "no extra restriction" on purpose: a dedicated server installs the port from its config, while
     * a single-player world has no reason to restrict its own owner.</p>
     */
    private static ToolAutonomy serverAutonomyCeiling() {
        return TianshuRuntimePorts.find(ServerAutonomyCeiling.class)
                .map(ServerAutonomyCeiling::max)
                .orElse(ToolAutonomy.FULL);
    }
}
