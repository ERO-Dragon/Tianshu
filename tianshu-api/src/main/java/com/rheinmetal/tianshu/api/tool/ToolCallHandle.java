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
     * @return true when this call accepted the first stop request. Read {@link #result()} for the outcome.
     */
    default boolean requestStop() {
        return false;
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
