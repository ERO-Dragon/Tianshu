package com.rheinmetal.tianshu.api.tool;

/** A cooperative cancellation flag a tool may poll; cancellation remains best effort. */
@FunctionalInterface
public interface CancellationSignal {

    CancellationSignal NEVER = () -> false;

    boolean isCancelled();

    /** Refuses the operation after checking cancellation at the point where its effects would begin. */
    default void throwIfCancelled() {
        if (isCancelled()) {
            throw new ToolException(ToolError.CANCELLED, "the call was cancelled");
        }
    }
}
