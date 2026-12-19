package com.rheinmetal.tianshu.api.tool;

import com.google.gson.JsonElement;

import java.util.concurrent.CompletableFuture;

/**
 * The bridge that a server-side tool travels over when the caller is on the client.
 *
 * <p>The platform installs one implementation when the server component is present; when it is absent the
 * registry answers {@link ToolError#UNSUPPORTED_SIDE} without trying. Keeping this as a port is what lets the
 * registry live in the platform-neutral API while the transport stays in the adapter.</p>
 */
public interface ServerToolChannel {

    /** One started request, keeping its result and controls tied to the same attempt. */
    interface Call {
        CompletableFuture<JsonElement> result();

        /** Requests a cooperative stop, keeping the original wait and deadline active. Acceptance is local only. */
        default boolean requestStop() {
            return false;
        }

        /** Detailed stop-request result. Acceptance does not confirm remote delivery or action completion. */
        default StopRequestStatus requestStopStatus() {
            if (result().isDone()) {
                return StopRequestStatus.ALREADY_FINISHED;
            }
            return requestStop() ? StopRequestStatus.ACCEPTED : StopRequestStatus.UNSUPPORTED;
        }

        /** Cancels this request when the channel supports it. */
        boolean cancel();

        /** Ends this wait at its deadline and requests a cooperative stop when supported. */
        boolean timeout();
    }

    /**
     * Whether a connection exists right now. The registry hides server tools while this is false, and answers
     * {@link ToolError#UNSUPPORTED_SIDE} for them, so a channel can stay installed across sessions.
     */
    default boolean available() {
        return true;
    }

    /**
     * Sends one call to the server component.
     *
     * @param id      the tool id
     * @param args    the JSON argument object
     * @param caller  who is asking
     * @param timeoutMillis the budget the registry already decided on
     * @return the JSON result, or a future failed with a {@link ToolException}
     */
    CompletableFuture<JsonElement> call(ToolId id, JsonElement args, ToolCaller caller, long timeoutMillis);

    /** A cooperative stop requests the action to finish. The original future carries its terminal receipt. */
    default CompletableFuture<JsonElement> call(ToolId id, JsonElement args, ToolCaller caller, long timeoutMillis,
                                                 CancellationSignal cancellation) {
        return call(id, args, caller, timeoutMillis);
    }

    /** Same call with a caller-chosen retry id and a cooperative stop signal. */
    default CompletableFuture<JsonElement> call(String requestId, ToolId id, JsonElement args, ToolCaller caller,
                                                 long timeoutMillis, CancellationSignal cancellation) {
        return call(requestId, id, args, caller, timeoutMillis);
    }

    /**
     * Starts a request and returns its controls. The default delegates cancellation and expiry by request id
     * and caller. Override this method to support cooperative stops bound to the exact attempt.
     */
    default Call startCall(String requestId, ToolId id, JsonElement args, ToolCaller caller, long timeoutMillis,
                           CancellationSignal cancellation) {
        CompletableFuture<JsonElement> result = call(requestId, id, args, caller, timeoutMillis, cancellation);
        return new Call() {
            @Override
            public CompletableFuture<JsonElement> result() {
                return result;
            }

            @Override
            public boolean cancel() {
                return ServerToolChannel.this.cancel(requestId, caller);
            }

            @Override
            public boolean timeout() {
                return ServerToolChannel.this.timeout(requestId, caller);
            }
        };
    }

    /** Same call with a caller-chosen retry id. Cancelling the returned future requests cancellation of that call. */
    default CompletableFuture<JsonElement> call(String requestId, ToolId id, JsonElement args, ToolCaller caller,
                                                long timeoutMillis) {
        return call(id, args, caller, timeoutMillis);
    }

    /** Best effort; true when a pending call was found and failed with {@link ToolError#CANCELLED}. */
    default boolean cancel(String requestId, ToolCaller caller) {
        return false;
    }

    /**
     * Gives up this local wait after its deadline and asks the server to stop cooperatively.
     * Implementations that own their timeout may already have completed this transition.
     */
    default boolean timeout(String requestId, ToolCaller caller) {
        return false;
    }
}
