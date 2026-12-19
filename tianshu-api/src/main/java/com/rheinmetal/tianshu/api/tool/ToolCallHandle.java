package com.rheinmetal.tianshu.api.tool;

import com.google.gson.JsonObject;

import java.util.concurrent.CompletableFuture;

/** One in-flight JSON tool call, local or across a server connection. */
public interface ToolCallHandle {

    /** The correlation id on the server connection, or an empty string for a local call. */
    String requestId();

    CompletableFuture<JsonObject> result();

    /**
     * Asks a cancelable action to stop and keeps waiting for its original receipt, locally or remotely.
     * A successful request can still race with success or failure. An expired wait or lost connection
     * leaves the outcome unconfirmed.
     *
     * @return true when this call locally accepted the first stop request. For a remote call, this does not confirm
     * delivery to the server. Read {@link #result()} for the action outcome.
     */
    default boolean requestStop() {
        return false;
    }

    /**
     * Requests a cooperative stop and explains whether this call locally accepted it, had already accepted one, had
     * finished, or cannot be stopped. For a remote call, acceptance does not confirm delivery to the server. Existing
     * implementations remain compatible and report rejected boolean requests as unsupported.
     */
    default StopRequestStatus requestStopStatus() {
        if (result().isDone()) {
            return StopRequestStatus.ALREADY_FINISHED;
        }
        return requestStop() ? StopRequestStatus.ACCEPTED : StopRequestStatus.UNSUPPORTED;
    }

    /**
     * Requests cancellation. A local tool declaring {@link ToolPolicy#cancelable()} receives a cooperative
     * signal. Its result stays pending until the tool responds or the wait expires. A remote cancellation
     * abandons the wait and asks the server to stop. In either case an action can finish before it stops.
     *
     * @return whether this call accepted the request. Inspect {@link #result()} for the actual outcome.
     */
    boolean cancel();
}
