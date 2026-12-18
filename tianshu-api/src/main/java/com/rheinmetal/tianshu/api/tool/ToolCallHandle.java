package com.rheinmetal.tianshu.api.tool;

import com.google.gson.JsonObject;

import java.util.concurrent.CompletableFuture;

/** One in-flight JSON tool call, local or across a server connection. */
public interface ToolCallHandle {

    /** The correlation id on the server connection, or an empty string for a local call. */
    String requestId();

    CompletableFuture<JsonObject> result();

    /**
     * Requests cancellation. A local tool declaring {@link ToolPolicy#cancelable()} receives a cooperative
     * signal. Its result stays pending until the tool responds or the wait expires. A remote cancellation
     * abandons the wait and asks the server to stop. In either case an action can finish before it stops.
     *
     * @return whether this call accepted the request. Inspect {@link #result()} for the actual outcome.
     */
    boolean cancel();
}
