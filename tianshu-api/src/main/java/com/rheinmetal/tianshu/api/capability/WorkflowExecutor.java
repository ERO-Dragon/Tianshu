package com.rheinmetal.tianshu.api.capability;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.api.tool.CancellationSignal;
import com.rheinmetal.tianshu.api.assembly.ServerTickPort;
import com.rheinmetal.tianshu.api.assembly.TianshuRuntimePorts;
import com.rheinmetal.tianshu.api.assembly.ServerTickPort;
import com.rheinmetal.tianshu.api.assembly.TianshuRuntimePorts;
import com.rheinmetal.tianshu.api.tool.RunBudget;
import com.rheinmetal.tianshu.api.tool.ToolCaller;
import com.rheinmetal.tianshu.api.tool.ToolSide;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Runs a published workflow, one node at a time, as the caller.
 *
 * <p>The rules this class exists for:</p>
 * <ol>
 *   <li><strong>Bounded</strong> — a plan may jump backwards, so "the list has a fixed length" is no longer the bound.
 *   The bound is the run's {@link RunBudget}: one step per node executed, at every nesting level, plus a deadline. A
 *   plan that loops is legal and stops when its steps or its time are gone, and it says which node it was on.</li>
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
 * <p>Order is a cursor, not an index walk: a node's routes decide where the run goes next, in the order they were
 * declared, and a node without routes goes to the next one. A linear plan is therefore a graph with one successor per
 * node, and a plan written before routes existed runs unchanged.</p>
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
                                                     RunBudget budget) {
        CancellationSignal stop = cancellation == null ? CancellationSignal.NEVER : cancellation;
        int total = plan.stepCount();
        RunBudget run = budget == null ? budgetFor(plan) : budget;
        Run course = new Run(plan, caller, side, stop, run, new WorkflowRunState(), new ArrayList<>(), total);
        try {
            WorkflowBinder.bindInputs(plan, args == null ? new JsonObject() : args, course.state);
        } catch (WorkflowBinder.BindingException refused) {
            return CompletableFuture.completedFuture(WorkflowRun.rejected(plan.id(), total, refused.getMessage()));
        }
        // The trace is released however the run ends: a watch that keeps asking the world questions after the run
        // answered is a leak, and the caller never sees the object that owns it.
        return course.from(0, 0)
                .thenApply(progress -> progress.outcome() != null
                        ? progress.outcome()
                        : WorkflowRun.finished(plan.id(), progress.executed(), total,
                                WorkflowBinder.outputs(plan, course.state),
                                List.copyOf(course.records)))
                .whenComplete((outcome, error) -> course.release());
    }

    /**
     * The account a run gets: one step per node it declares, and a deadline at twice what it said it would cost.
     *
     * <p>A routed plan may visit a node more than once, so its budget is larger — the multiple is the room a loop gets
     * before it is stopped, and it is the only place that number is written down.</p>
     */
    private static RunBudget budgetFor(WorkflowDeclaration plan) {
        boolean routed = plan.steps().stream().anyMatch(WorkflowStep::routed);
        int steps = routed ? plan.stepCount() * LOOPS_PER_NODE : plan.stepCount();
        return RunBudget.of(steps, Duration.ofSeconds(Math.max(1L, plan.expectedSeconds() * 2L)),
                plan.id().toString());
    }

    /** How many times a looping plan may come back through a node before the run is out of steps. */
    private static final int LOOPS_PER_NODE = 8;

    /** One run: the cursor, what it has produced, and the trace it carries. */
    private static final class Run {
        private final WorkflowDeclaration plan;
        private final ToolCaller caller;
        private final ToolSide side;
        private final CancellationSignal stop;
        private final RunBudget budget;
        private final WorkflowRunState state;
        private final List<WorkflowRun.StepRecord> records;
        private final int total;
        private final Map<String, Integer> indexByName = new HashMap<>();
        private volatile Runnable pendingTick;

        Run(WorkflowDeclaration plan, ToolCaller caller, ToolSide side, CancellationSignal stop, RunBudget budget,
            WorkflowRunState state, List<WorkflowRun.StepRecord> records, int total) {
            this.plan = plan;
            this.caller = caller;
            this.side = side;
            this.stop = stop;
            this.budget = budget;
            this.state = state;
            this.records = records;
            this.total = total;
            for (int at = 0; at < plan.steps().size(); at++) {
                indexByName.put(plan.steps().get(at).name(), at);
            }
        }

        /** Runs the node at {@code index} and whatever its routes lead to. An empty outcome means "run again". */
        CompletableFuture<Progress> from(int index, int executed) {
            if (index < 0) {
                return CompletableFuture.completedFuture(new Progress(executed, null));
            }
            if (stop.isCancelled()) {
                return CompletableFuture.completedFuture(new Progress(executed, WorkflowRun.stoppedAt(plan.id(),
                        executed, total, WorkflowBinder.outputs(plan, state), List.copyOf(records))));
            }
            if (budget.expired() || !budget.spendStep()) {
                return CompletableFuture.completedFuture(exhausted(index, executed));
            }
            WorkflowStep node = plan.steps().get(index);
            if (node.guarded()) {
                boolean allowed;
                try {
                    allowed = WorkflowBinder.test(node.guard(), node, state);
                } catch (WorkflowBinder.BindingException unresolved) {
                    records.add(new WorkflowRun.StepRecord(index, node.name(), node.capability(), false,
                            unresolved.getMessage()));
                    return CompletableFuture.completedFuture(failed(index, node, executed, unresolved.getMessage()));
                }
                if (!allowed) {
                    // Skipped, not failed: the plan asked to look first and the world said "not now". The step is spent
                    // — looking is not free — and the record says the node was passed over.
                    records.add(new WorkflowRun.StepRecord(index, node.name(), node.capability(), true,
                            "skipped: its guard did not hold"));
                    return from(node.skipTo().isEmpty() ? -1 : indexByName.get(node.skipTo()), executed);
                }
            }
            JsonObject nodeArgs;
            try {
                nodeArgs = WorkflowBinder.resolve(node, state);
            } catch (WorkflowBinder.BindingException unresolved) {
                records.add(new WorkflowRun.StepRecord(index, node.name(), node.capability(), false,
                        unresolved.getMessage()));
                return CompletableFuture.completedFuture(failed(index, node, executed, unresolved.getMessage()));
            }
            // A watched node runs under a cancellation signal the watch can pull, so "stop that" is the same mechanism
            // as "the caller is gone" instead of a second way to interrupt a tool.
            //
            // Whether the node was left early is decided by whichever comes first: the watch firing, or the node
            // settling. A flag would be read by whoever gets there second — and a trigger that arrives in the same
            // tick as the answer would be silently dropped, which is exactly the case an interrupted action creates.
            CompletableFuture<Boolean> leftEarly = node.watched() ? new CompletableFuture<>() : null;
            CancellationSignal signal = leftEarly == null
                    ? stop
                    : () -> stop.isCancelled() || leftEarly.isDone() && leftEarly.join();
            CompletableFuture<JsonObject> dispatch = CapabilityCatalog.invoke(node.capability(), nodeArgs, caller, side,
                    signal, budget);
            if (leftEarly != null) {
                var heartbeat = TianshuRuntimePorts.find(ServerTickPort.class);
                if (heartbeat.isEmpty()) {
                    String reason = "watches the world but this runtime has no server tick heartbeat to poll on";
                    records.add(new WorkflowRun.StepRecord(index, node.name(), node.capability(), false, reason));
                    return CompletableFuture.completedFuture(failed(index, node, executed, reason));
                }
                dispatch.whenComplete((answer, error) -> leftEarly.complete(false));
                poll(heartbeat.get(), node.watch(), leftEarly, dispatch);
            }
            if (node.timeoutSeconds() > 0) {
                // The action may still be finishing when this fires: the run reports what it could confirm and stops
                // waiting, which is the only honest thing to do about a node that stopped answering.
                dispatch = dispatch.orTimeout(node.timeoutSeconds(), java.util.concurrent.TimeUnit.SECONDS);
            }
            return dispatch
                    .handle((answer, error) -> {
                        String refusal = error instanceof java.util.concurrent.TimeoutException
                                ? "no answer within " + node.timeoutSeconds() + "s"
                                : refusalOf(answer, error);
                        if (refusal != null) {
                            records.add(new WorkflowRun.StepRecord(index, node.name(), node.capability(), false,
                                    refusal));
                            return failed(index, node, executed, refusal);
                        }
                        state.putNodeResult(node.name(), resultOf(answer));
                        records.add(new WorkflowRun.StepRecord(index, node.name(), node.capability(), true, ""));
                        try {
                            WorkflowBinder.applyUpdate(node, state);
                        } catch (WorkflowBinder.BindingException unresolved) {
                            return failed(index, node, executed, unresolved.getMessage());
                        }
                        return new Progress(executed + 1, null);
                    })
                    .thenCompose(progress -> {
                        if (progress.outcome() != null) {
                            return CompletableFuture.completedFuture(progress);
                        }
                        try {
                            if (leftEarly != null && leftEarly.join()) {
                                // The node was asked to stop; the run goes where the plan said. Its own record stays
                                // as it is — that is what it answered — and this one says what the run decided.
                                records.add(new WorkflowRun.StepRecord(index, node.name(), node.capability(), true,
                                        "watched: asked to stop, the run went where the plan said",
                                        WorkflowRun.Exit.INTERRUPTED));
                                return from(node.skipTo().isEmpty() ? -1 : indexByName.get(node.skipTo()),
                                        progress.executed());
                            }
                            return from(next(node, index), progress.executed());
                        } catch (PlainFailure unusableRoute) {
                            // A route that cannot be decided ends the run as this node failure: continuing would
                            // take a branch nobody chose.
                            return CompletableFuture.completedFuture(failed(index, node, progress.executed(),
                                    unusableRoute.getMessage()));
                        }
                    });
        }

        /** Where this node sends the run: its own fallback for a linear plan, its routes for a routed one. */
        private int next(WorkflowStep node, int index) {
            if (!node.routed()) {
                int following = index + 1;
                return following < total ? following : -1;
            }
            for (WorkflowRoute route : node.routes()) {
                boolean taken;
                try {
                    taken = WorkflowBinder.test(route.when(), node, state);
                } catch (WorkflowBinder.BindingException unresolved) {
                    records.add(new WorkflowRun.StepRecord(index, node.name(), node.capability(), false,
                            unresolved.getMessage()));
                    // A condition that cannot be evaluated is a failure of this node, not "false": the plan would
                    // otherwise take a branch nobody chose.
                    throw new PlainFailure(unresolved.getMessage());
                }
                if (taken) {
                    return route.ends() ? -1 : indexByName.get(route.to());
                }
            }
            // The declaration check requires a fallback, so this is only reachable if a plan was built by hand.
            throw new PlainFailure("node '" + node.name() + "' took no route: its declaration has no fallback");
        }

        /**
         * Asks the probe once per tick until the node settles or the watch fires.
         *
         * <p>Each probe call is an ordinary capability call, so the answer comes back on the same path any other call
         * does; a probe that fails is simply not a trigger — the node keeps running and the next tick asks again, which
         * is the behaviour a read-only observer should have.</p>
         */
        private void poll(ServerTickPort heartbeat, NodeWatch watch, CompletableFuture<Boolean> leftEarly,
                          CompletableFuture<JsonObject> dispatch) {
            Runnable tick = new Runnable() {
                @Override
                public void run() {
                    if (dispatch.isDone() || leftEarly.isDone()) {
                        return;
                    }
                    CapabilityCatalog.invoke(watch.probe(), watch.probeArgs(), caller, side, stop)
                            .whenComplete((answer, error) -> {
                                if (error == null && NodeWatch.firedIn(answer)) {
                                    leftEarly.complete(true);
                                }
                                if (!dispatch.isDone() && !leftEarly.isDone()) {
                                    heartbeat.onNextTick(this);
                                }
                            });
                }
            };
            heartbeat.onNextTick(tick);
        }

        /** Keeps the one outstanding tick, so leaving the run can cancel it instead of letting it fire. */
        private void schedule(ServerTickPort heartbeat, Runnable tick) {
            pendingTick = heartbeat.onNextTick(tick);
        }

        /** Stops watching. Called once per run, on every path, including the ones that failed. */
        void release() {
            Runnable pending = pendingTick;
            pendingTick = null;
            if (pending != null) {
                pending.run();
            }
        }

        private Progress failed(int index, WorkflowStep node, int executed, String reason) {
            return new Progress(executed, WorkflowRun.failedAt(plan.id(), executed, total, index,
                    describe(index, node, reason), WorkflowBinder.outputs(plan, state), List.copyOf(records)));
        }

        private Progress exhausted(int index, int executed) {
            WorkflowStep node = plan.steps().get(index);
            records.add(new WorkflowRun.StepRecord(index, node.name(), node.capability(), false,
                    budget.describeExhaustion()));
            return failed(index, node, executed, budget.describeExhaustion());
        }

        private String describe(int index, WorkflowStep node, String reason) {
            String provider = CapabilityCatalog.find(node.capability())
                    .filter(row -> CapabilityAccess.visibleTo(row, caller))
                    .map(CapabilityDescriptor::provider)
                    .orElse("no registered provider");
            return "node " + (index + 1) + " '" + node.name() + "' (" + node.capability() + ", provided by " + provider
                    + "): " + reason;
        }
    }

    /** Raised inside the chain to end a run on a node-level problem the declaration should have prevented. */
    private static final class PlainFailure extends RuntimeException {
        PlainFailure(String message) {
            super(message);
        }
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
}
