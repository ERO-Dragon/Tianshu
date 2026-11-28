package com.rheinmetal.tianshu.api.capability;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.api.tool.CancellationSignal;
import com.rheinmetal.tianshu.api.tool.ToolCaller;
import com.rheinmetal.tianshu.api.tool.ToolSide;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Runs a published workflow, one node at a time, as the caller.
 *
 * <p>The rules this class exists for:</p>
 * <ol>
 *   <li><strong>Bounded</strong> — a plan is a fixed list of nodes, so the number of calls is fixed when it is declared.
 *   Nothing in a linear plan can loop; a node count that only the runtime knows is a later shape, and it arrives with
 *   its own budget rather than by weakening this one.</li>
 *   <li><strong>Refused before the world moves</strong> — the public inputs are bound and checked before the first node
 *   is dispatched, so a call with a missing or mistyped argument does not leave half a plan behind.</li>
 *   <li><strong>Stoppable</strong> — the cancellation signal is read between nodes, which is the granularity a plan
 *   actually has: a node already in flight cannot be resumed, but the run stops there and says how far it got.</li>
 *   <li><strong>Judged as the caller</strong> — nodes go through {@link CapabilityCatalog#invoke} with the caller's
 *   identity, so a shared workflow can never hand its caller the provider's permissions.</li>
 *   <li><strong>Attributed</strong> — a failure names the node, the capability and the module that provides it, and a
 *   run carries the fields it was declared to return.</li>
 * </ol>
 *
 * <p>Data binding is the same idea as the rest of the channel: the declaration says where a value comes from, the
 * executor resolves it and the value travels as data. Nothing here interprets an expression, and no node can read a
 * value that has not been produced.</p>
 *
 * <p>The executor does not swallow failures: it stops the run, because the nodes after a failed one were written
 * assuming it worked.</p>
 */
public final class WorkflowExecutor {

    private WorkflowExecutor() {
    }

    /** Runs a plan with no caller arguments. */
    public static CompletableFuture<WorkflowRun> run(WorkflowDeclaration plan, ToolCaller caller, ToolSide side,
                                                     CancellationSignal cancellation) {
        return run(plan, new JsonObject(), caller, side, cancellation);
    }

    /**
     * Runs a plan with the caller's arguments.
     *
     * <p>{@code args} is the same object the model sent: it is what the declared inputs are read from, so the tool
     * entry and the catalogue entry produce one result because they hand over the same thing.</p>
     */
    public static CompletableFuture<WorkflowRun> run(WorkflowDeclaration plan, JsonObject args, ToolCaller caller,
                                                     ToolSide side, CancellationSignal cancellation) {
        return run(plan, args, caller, side, cancellation, budgetFor(plan));
    }

    /**
     * Runs a plan inside a run that already exists.
     *
     * <p>{@code budget} belongs to the run, not to this plan: a workflow invoked as a node spends the remaining steps
     * of its caller. A node that cannot get a deeper level is refused before it starts rather than left to recurse
     * into a stack.</p>
     */
    public static CompletableFuture<WorkflowRun> run(WorkflowDeclaration plan, JsonObject args, ToolCaller caller,
                                                     ToolSide side, CancellationSignal cancellation,
                                                     com.rheinmetal.tianshu.api.tool.RunBudget budget) {
        CancellationSignal stop = cancellation == null ? CancellationSignal.NEVER : cancellation;
        int total = plan.stepCount();
        final com.rheinmetal.tianshu.api.tool.RunBudget run = budget == null ? budgetFor(plan) : budget;
        WorkflowRunState state = new WorkflowRunState();
        try {
            WorkflowBinder.bindInputs(plan, args == null ? new JsonObject() : args, state);
        } catch (WorkflowBinder.BindingException refused) {
            return CompletableFuture.completedFuture(WorkflowRun.rejected(plan.id(), total, refused.getMessage()));
        }

        List<WorkflowRun.StepRecord> records = new ArrayList<>();
        CompletableFuture<Progress> chain = CompletableFuture.completedFuture(new Progress(0, null));
        for (int index = 0; index < total; index++) {
            final int step = index;
            final WorkflowStep node = plan.steps().get(index);
            chain = chain.thenCompose(progress -> {
                if (progress.outcome() != null) {
                    return CompletableFuture.completedFuture(progress);
                }
                if (stop.isCancelled()) {
                    return CompletableFuture.completedFuture(new Progress(progress.executed(),
                            WorkflowRun.stoppedAt(plan.id(), progress.executed(), total,
                                    WorkflowBinder.outputs(plan, state), List.copyOf(records))));
                }
                if (run.expired() || !run.spendStep()) {
                    records.add(new WorkflowRun.StepRecord(step, node.name(), node.capability(), false,
                            run.describeExhaustion()));
                    return CompletableFuture.completedFuture(fail(plan, caller, progress, total, step, node,
                            run.describeExhaustion(), state, records));
                }
                JsonObject nodeArgs;
                try {
                    nodeArgs = WorkflowBinder.resolve(node, state);
                } catch (WorkflowBinder.BindingException unresolved) {
                    records.add(new WorkflowRun.StepRecord(step, node.name(), node.capability(), false,
                            unresolved.getMessage()));
                    return CompletableFuture.completedFuture(fail(plan, caller, progress, total, step, node,
                            unresolved.getMessage(), state, records));
                }
                return CapabilityCatalog.invoke(node.capability(), nodeArgs, caller, side, stop, run)
                        .handle((answer, error) -> {
                            String refusal = refusalOf(answer, error);
                            if (refusal != null) {
                                records.add(new WorkflowRun.StepRecord(step, node.name(), node.capability(), false,
                                        refusal));
                                return fail(plan, caller, progress, total, step, node, refusal, state, records);
                            }
                            state.putNodeResult(node.name(), resultOf(answer));
                            records.add(new WorkflowRun.StepRecord(step, node.name(), node.capability(), true, ""));
                            try {
                                WorkflowBinder.applyUpdate(node, state);
                            } catch (WorkflowBinder.BindingException unresolved) {
                                return fail(plan, caller, progress, total, step, node, unresolved.getMessage(), state,
                                        records);
                            }
                            return new Progress(progress.executed() + 1, null);
                        });
            });
        }
        return chain.thenApply(progress -> progress.outcome() != null
                ? progress.outcome()
                : WorkflowRun.finished(plan.id(), total, WorkflowBinder.outputs(plan, state), List.copyOf(records)));
    }

    private static Progress fail(WorkflowDeclaration plan, ToolCaller caller, Progress progress, int total, int step, WorkflowStep node,
                                 String reason, WorkflowRunState state, List<WorkflowRun.StepRecord> records) {
        return new Progress(progress.executed(), WorkflowRun.failedAt(plan.id(), progress.executed(), total, step,
                describe(step, node, reason, caller), WorkflowBinder.outputs(plan, state), List.copyOf(records)));
    }

    /**
     * The account a run gets: one step per node it declares, and a deadline at twice what it said it would cost.
     *
     * <p>The step count is the old bound — a linear plan costs exactly one step per node. A plan that jumps backwards
     * is a different shape and will declare its own budget when routes arrive; until then this is the honest number.</p>
     */
    private static com.rheinmetal.tianshu.api.tool.RunBudget budgetFor(WorkflowDeclaration plan) {
        return com.rheinmetal.tianshu.api.tool.RunBudget.of(plan.stepCount(),
                java.time.Duration.ofSeconds(Math.max(1L, plan.expectedSeconds() * 2L)), plan.id().toString());
    }

    /** Steps that succeeded so far, and the outcome if the run already ended. */
    private record Progress(int executed, WorkflowRun outcome) {
    }

    /**
     * The payload a node's result contributes to binding: the tool's {@code result} object when it has one, otherwise
     * the answer itself.
     */
    private static JsonObject resultOf(JsonObject answer) {
        if (answer == null) {
            return new JsonObject();
        }
        JsonElement result = answer.get("result");
        return result != null && result.isJsonObject() ? result.getAsJsonObject() : answer;
    }

    /** Null when the answer means "the step worked"; a reason otherwise. */
    private static String refusalOf(JsonObject answer, Throwable error) {
        if (error != null) {
            return error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
        }
        if (answer == null) {
            return "the capability answered nothing";
        }
        JsonElement ok = answer.get("ok");
        if (ok != null && ok.isJsonPrimitive() && ok.getAsJsonPrimitive().isBoolean() && ok.getAsBoolean()) {
            return null;
        }
        String code = answer.has("code") ? answer.get("code").getAsString() : "FAILED";
        String message = answer.has("error") ? answer.get("error").getAsString() : "";
        return message.isBlank() ? code : code + " " + message;
    }

    private static String describe(int index, WorkflowStep node, String reason, ToolCaller caller) {
        String provider = CapabilityCatalog.find(node.capability())
                .filter(row -> CapabilityAccess.visibleTo(row, caller))
                .map(CapabilityDescriptor::provider)
                .orElse("no registered provider");
        return "node " + (index + 1) + " '" + node.name() + "' (" + node.capability() + ", provided by " + provider
                + "): " + reason;
    }
}