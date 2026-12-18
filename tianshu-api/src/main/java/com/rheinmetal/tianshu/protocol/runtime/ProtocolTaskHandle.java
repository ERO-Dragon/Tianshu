package com.rheinmetal.tianshu.protocol.runtime;

import java.util.Optional;
import java.util.concurrent.CompletionStage;

public interface ProtocolTaskHandle {
    String taskId();

    String moduleId();

    String envelopeId();

    ExecutionLane lane();

    ProtocolTaskState state();

    Optional<Throwable> failureCause();

    /** Completes with the terminal state after this task has released its execution resources. */
    CompletionStage<ProtocolTaskState> settlement();

    boolean cancel(String reason);

    boolean isDone();

    boolean isRunning();
}
