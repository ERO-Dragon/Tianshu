package com.rheinmetal.tianshu.api.capability;

import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.api.assembly.ServerTickPort;
import com.rheinmetal.tianshu.api.tool.CancellationSignal;
import com.rheinmetal.tianshu.api.tool.RunBudget;

import java.util.concurrent.CompletableFuture;

/** Cancellation and the optional one-shot tick registration owned by one invocation of a node. */
final class WorkflowNodeObservation implements CancellationSignal {
    private final CancellationSignal parent;
    private final RunBudget budget;
    private volatile boolean interrupted;
    private volatile String failure;
    private volatile boolean closed;
    private Runnable pending;

    WorkflowNodeObservation(CancellationSignal parent, RunBudget budget) {
        this.parent = parent;
        this.budget = budget;
    }

    @Override
    public boolean isCancelled() {
        return closed || interrupted || failure != null || parent.isCancelled() || budget.expired();
    }

    void start(ServerTickPort ticks, NodeWatch watch, CapabilityHandler probe, CapabilityContext context,
               CompletableFuture<JsonObject> reply) {
        class Poll implements Runnable {
            void schedule() {
                synchronized (WorkflowNodeObservation.this) {
                    if (!reply.isDone() && !isCancelled()) {
                        pending = ticks.onNextTick(this);
                    }
                }
            }

            @Override
            public void run() {
                if (reply.isDone() || isCancelled()) {
                    return;
                }
                probe.invoke(context, watch.probeArgs()).whenComplete((answer, error) -> {
                    synchronized (WorkflowNodeObservation.this) {
                        if (reply.isDone() || isCancelled()) {
                            return;
                        }
                        String refusal = WorkflowExecutor.refusalOf(answer, error);
                        if (refusal != null) {
                            failure = "observation " + watch.probe() + ": " + refusal;
                        } else if (NodeWatch.firedIn(answer)) {
                            interrupted = true;
                        } else {
                            schedule();
                        }
                    }
                });
            }
        }
        new Poll().schedule();
    }

    String failure() {
        return failure;
    }

    synchronized boolean finish() {
        closed = true;
        if (pending != null) {
            pending.run();
            pending = null;
        }
        return interrupted;
    }
}
