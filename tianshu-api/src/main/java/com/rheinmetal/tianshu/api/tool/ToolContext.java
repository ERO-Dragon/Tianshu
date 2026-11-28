package com.rheinmetal.tianshu.api.tool;

import java.util.Objects;

/**
 * Everything a tool implementation is allowed to know about one call.
 *
 * <p>It carries no game objects on purpose: a tool that needs live game state captures its own handle when it
 * registers, which keeps this type usable from the platform-neutral layer. The context exists so a tool can
 * adapt its result to the caller and the side, not so it can reach around the ports. The cancellation signal
 * is cooperative: a tool that never reads it still finishes normally.</p>
 *
 * <p>The budget is present when this call is one node of a larger run — it is how a workflow hands its remaining steps
 * and its deadline down to a node, including a node that is itself a workflow. A call that is not part of a run carries
 * {@link RunBudget#unlimited()}, so a tool never has to ask whether it is being budgeted.</p>
 */
public record ToolContext(ToolCaller caller, ToolSide side, CancellationSignal cancellation, RunBudget budget) {

    public ToolContext {
        Objects.requireNonNull(caller, "caller");
        Objects.requireNonNull(side, "side");
        cancellation = cancellation == null ? CancellationSignal.NEVER : cancellation;
        budget = budget == null ? RunBudget.unlimited() : budget;
    }

    public ToolContext(ToolCaller caller, ToolSide side, CancellationSignal cancellation) {
        this(caller, side, cancellation, RunBudget.unlimited());
    }

    public ToolContext(ToolCaller caller, ToolSide side) {
        this(caller, side, CancellationSignal.NEVER, RunBudget.unlimited());
    }

    /**
     * The same call with a different cancellation signal.
     *
     * <p>Every other part of the context — who is calling, from which side, under which budget — is the call's own and
     * must survive the adaptation. Rebuilding the record by hand instead of through here is how the budget was dropped
     * on the way to a tool and a nested plan quietly got a fresh account.</p>
     */
    public ToolContext withCancellation(CancellationSignal replacement) {
        return new ToolContext(caller, side, replacement, budget);
    }
}