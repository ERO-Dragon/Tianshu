package com.rheinmetal.tianshu.api.capability;

import com.google.gson.JsonElement;
import com.rheinmetal.tianshu.api.game.ActionReport;
import com.rheinmetal.tianshu.api.game.WorldEventSession;
import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.api.tool.CancellationSignal;
import com.rheinmetal.tianshu.api.assembly.ServerTickPort;
import com.rheinmetal.tianshu.api.assembly.TianshuRuntimePorts;
import com.rheinmetal.tianshu.api.tool.RunBudget;
import com.rheinmetal.tianshu.api.tool.TianshuTools;
import com.rheinmetal.tianshu.api.tool.ToolCaller;
import com.rheinmetal.tianshu.api.tool.ToolError;
import com.rheinmetal.tianshu.api.tool.ToolException;
import com.rheinmetal.tianshu.api.tool.ToolSide;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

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
        return run(plan, args, caller, side, cancellation, WorkflowBudget.forPlan(plan));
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
        RunBudget run = budget == null ? WorkflowBudget.forPlan(plan) : budget;
        WorkflowRunState state;
        try {
            state = new WorkflowRunState(WorkflowBinder.bindInputs(plan, args == null ? new JsonObject() : args),
                    plan.eventStreams());
        } catch (WorkflowBinder.BindingException refused) {
            return CompletableFuture.completedFuture(WorkflowRun.rejected(plan.id(), total, refused.getMessage()));
        }
        return new Run(plan, caller, side, stop, run, state).start();
    }

    /** One run: the cursor, what it has produced, and the trace it carries. */
    private static final class Run {
        private final WorkflowDeclaration plan;
        private final ToolCaller caller;
        private final ToolSide side;
        private final CancellationSignal stop;
        private final RunBudget budget;
        private final WorkflowRunState state;
        private final List<WorkflowRun.StepRecord> records = new ArrayList<>();
        private final int total;
        private final Map<String, Integer> indexByName = new HashMap<>();
        private int transitions;
        private final WorldEventSession session;
        private final WorkflowEventObservation runEvents;
        private final Map<String, List<WorkflowEventRule>> rules = new HashMap<>();
        private final Map<String, List<WorkflowEventStream>> streams = new HashMap<>();

        Run(WorkflowDeclaration plan, ToolCaller caller, ToolSide side, CancellationSignal stop, RunBudget budget,
            WorkflowRunState state) {
            this.plan = plan;
            this.caller = caller;
            this.side = side;
            this.stop = stop;
            this.budget = budget;
            this.state = state;
            this.total = plan.stepCount();
            session = plan.events().isEmpty() && plan.eventStreams().isEmpty() ? null : WorldEventSession.current(side);
            runEvents = new WorkflowEventObservation(session, state);
            for (var rule : plan.events()) {
                rules.computeIfAbsent(rule.node(), ignored -> new ArrayList<>()).add(rule);
            }
            for (var stream : plan.eventStreams()) {
                streams.computeIfAbsent(stream.node(), ignored -> new ArrayList<>()).add(stream);
            }
            for (int at = 0; at < plan.steps().size(); at++) {
                indexByName.put(plan.steps().get(at).name(), at);
            }
        }

        CompletableFuture<WorkflowRun> start() {
            if (rules.isEmpty() && streams.isEmpty() || stop.isCancelled()) return from(0, 0);
            if (session == null) {
                return CompletableFuture.completedFuture(WorkflowRun.rejected(plan.id(), total, "world event session unavailable"));
            }
            var running = runEvents.open(rules.getOrDefault("", List.of()), streams.getOrDefault("", List.of()),
                            caller, side, budget, stop)
                    .thenCompose(ignored -> from(0, 0));
            running.whenComplete((result, error) -> runEvents.close());
            return running;
        }

        /** Runs the node at the cursor and follows its transitions to a terminal receipt. */
        CompletableFuture<WorkflowRun> from(int index, int executed) {
            if (stop.isCancelled()) {
                return CompletableFuture.completedFuture(stopped(executed));
            }
            if (runEvents.failure() != null) {
                int at = index < 0 ? records.get(records.size() - 1).index() : index;
                return CompletableFuture.completedFuture(failed(at, plan.steps().get(at), executed, runEvents.failure()));
            }
            if (index < 0) {
                return CompletableFuture.completedFuture(finish(executed));
            }
            if (budget.expired() || !budget.spendStep()) {
                return CompletableFuture.completedFuture(exhausted(index, executed));
            }
            var redirected = runEvents.take();
            if (redirected != null) {
                return advance(index, accept(redirected), executed);
            }
            WorkflowStep node = plan.steps().get(index);
            if (node.guarded()) {
                boolean allowed;
                try {
                    allowed = WorkflowBinder.test(node.guard(), node, state);
                } catch (WorkflowBinder.BindingException unresolved) {
                    return CompletableFuture.completedFuture(failed(index, node, executed, unresolved.getMessage()));
                }
                if (!allowed) {
                    // Skipped, not failed: the plan asked to look first and the world said "not now". The step is spent
                    // — looking is not free — and the record says the node was passed over.
                    records.add(new WorkflowRun.StepRecord(index, node.name(), node.capability(), true,
                            "skipped: its guard did not hold", WorkflowRun.Exit.SKIPPED));
                    return advance(index, target(node.skipTo()), executed);
                }
            }
            JsonObject nodeArgs;
            try {
                nodeArgs = WorkflowBinder.resolve(node, state);
            } catch (WorkflowBinder.BindingException unresolved) {
                return CompletableFuture.completedFuture(failed(index, node, executed, unresolved.getMessage()));
            }
            ServerTickPort heartbeat = node.watched() ? TianshuRuntimePorts.find(ServerTickPort.class).orElse(null) : null;
            if (node.watched() && heartbeat == null) {
                return CompletableFuture.completedFuture(failed(index, node, executed,
                        "watches the world but this runtime has no server tick heartbeat to poll on"));
            }
            CapabilityHandler probe;
            try {
                probe = node.watched() ? CapabilityCatalog.readProbe(node.watch().probe(), caller, side, budget) : null;
            } catch (IllegalArgumentException unavailable) {
                return CompletableFuture.completedFuture(failed(index, node, executed, unavailable.getMessage()));
            }
            List<WorkflowEventRule> localRules = rules.getOrDefault(node.name(), List.of());
            List<WorkflowEventStream> localStreams = streams.getOrDefault(node.name(), List.of());
            if (localRules.isEmpty() && localStreams.isEmpty()) {
                return dispatch(index, executed, node, nodeArgs, heartbeat, probe, null);
            }
            var local = new WorkflowEventObservation(session, state);
            return local.open(localRules, localStreams, caller, side, budget, stop).thenCompose(ignored ->
                    dispatch(index, executed, node, nodeArgs, heartbeat, probe, local))
                    .whenComplete((result, error) -> local.close());
        }

        private CompletableFuture<WorkflowRun> dispatch(int index, int executed, WorkflowStep node, JsonObject nodeArgs,
                ServerTickPort heartbeat, CapabilityHandler probe, WorkflowEventObservation local) {
            String initialFailure = local == null ? null : local.failure();
            if (initialFailure == null) initialFailure = runEvents.failure();
            if (initialFailure != null) {
                if (local != null) local.close();
                return CompletableFuture.completedFuture(failed(index, node, executed, initialFailure));
            }
            if (stop.isCancelled()) {
                if (local != null) local.close();
                return CompletableFuture.completedFuture(stopped(executed));
            }
            if (budget.expired()) {
                if (local != null) local.close();
                return CompletableFuture.completedFuture(exhausted(index, executed));
            }
            var initialRoute = runEvents.take();
            if (initialRoute == null && local != null) initialRoute = local.take();
            if (initialRoute != null) {
                if (local != null) local.close();
                records.add(new WorkflowRun.StepRecord(index, node.name(), node.capability(), true, "", WorkflowRun.Exit.SKIPPED));
                return advance(index, accept(initialRoute), executed);
            }
            String tooLong = doesNotFit(node);
            if (tooLong != null) {
                if (local != null) local.close();
                return CompletableFuture.completedFuture(failed(index, node, executed, tooLong, ToolError.TIMEOUT));
            }
            RunBudget nodeBudget = budget.limitedToSeconds(node.timeoutSeconds());
            CancellationSignal cancellation = session == null ? stop : () -> stop.isCancelled()
                    || runEvents.triggered() || (local != null && local.triggered());
            var observation = new WorkflowNodeObservation(cancellation, nodeBudget);
            var reply = CapabilityCatalog.invoke(node.capability(), nodeArgs, caller, side, observation, nodeBudget).copy();
            long remaining = nodeBudget.remainingNanos();
            if (remaining < Long.MAX_VALUE) {
                reply.orTimeout(remaining, TimeUnit.NANOSECONDS);
            }
            if (node.watched()) {
                observation.start(heartbeat, node.watch(), probe, new CapabilityContext(caller, side, observation), reply);
            }
            return reply.handle((answer, error) -> {
                boolean interrupted = observation.finish();
                if (local != null) local.close();
                WorkflowEventObservation.Transition eventRoute = runEvents.take();
                if (eventRoute == null && local != null) eventRoute = local.take();
                String eventFailure = runEvents.failure();
                if (eventFailure == null && local != null) eventFailure = local.failure();
                interrupted |= eventRoute != null;
                Throwable cause = unwrap(error);
                if (cause instanceof TimeoutException) {
                    String reason = nodeBudget == budget ? "run '" + budget.owner() + "' ran out of time"
                            : "no answer within " + node.timeoutSeconds() + "s";
                    return CompletableFuture.completedFuture(failed(index, node, executed, reason, ToolError.TIMEOUT, true));
                }
                String refusal = refusalOf(answer, cause);
                ToolException typedFailure = cause instanceof ToolException typed ? typed : null;
                ToolError code = ToolError.fromWire(field(answer, "code", ""),
                        typedFailure == null ? ToolError.FAILED : typedFailure.code());
                boolean unconfirmed = TianshuTools.isUnconfirmed(answer)
                        || typedFailure != null && typedFailure.unconfirmed();
                if (refusal != null && unconfirmed) {
                    return CompletableFuture.completedFuture(failed(index, node, executed, refusal, code, true));
                }
                // A redirected node can supply facts to the recovery branch. Only normal completion applies updates.
                if (refusal == null) {
                    state.putNodeResult(node.name(), resultOf(answer));
                } else if (answer != null && answer.has("report")) {
                    JsonObject partial = new JsonObject();
                    partial.add("report", answer.get("report"));
                    state.putNodeResult(node.name(), partial);
                }
                boolean confirmedStop = code == ToolError.CANCELLED;
                if (refusal != null && !((interrupted || eventFailure != null || observation.failure() != null) && confirmedStop)) {
                    if (confirmedStop && stop.isCancelled()) {
                        records.add(new WorkflowRun.StepRecord(index, node.name(), node.capability(), false, refusal));
                        return CompletableFuture.completedFuture(stopped(executed));
                    }
                    return CompletableFuture.completedFuture(failed(index, node, executed, refusal, code));
                }
                if (eventFailure != null) return CompletableFuture.completedFuture(failed(index, node, executed, eventFailure));
                if (observation.failure() != null) {
                    return CompletableFuture.completedFuture(failed(index, node, executed, observation.failure()));
                }
                if (interrupted) {
                    records.add(new WorkflowRun.StepRecord(index, node.name(), node.capability(), true,
                            refusal == null ? "" : refusal, WorkflowRun.Exit.INTERRUPTED));
                    return advance(index, eventRoute == null ? target(node.skipTo()) : accept(eventRoute), executed + 1);
                }
                try {
                    WorkflowBinder.applyUpdate(node, state);
                    int following = next(node, index);
                    records.add(new WorkflowRun.StepRecord(index, node.name(), node.capability(), true, ""));
                    return advance(index, following, executed + 1);
                } catch (WorkflowBinder.BindingException invalid) {
                    return CompletableFuture.completedFuture(failed(index, node, executed + 1, invalid.getMessage()));
                }
            }).thenCompose(result -> result);
        }

        private WorkflowRun stopped(int executed) {
            runEvents.close();
            return WorkflowRun.stoppedAt(plan.id(), executed, total, WorkflowBinder.outputs(plan, state, true),
                    records, terminalReport());
        }

        private ActionReport terminalReport() {
            if (records.isEmpty()) {
                return null;
            }
            JsonObject result = state.nodeResult(records.get(records.size() - 1).node());
            return result == null ? null : TianshuTools.readActionReport(result.get("report"));
        }

        private WorkflowRun finish(int executed) {
            runEvents.close();
            try {
                return WorkflowRun.finished(plan.id(), executed, total, WorkflowBinder.outputs(plan, state, false), records);
            } catch (WorkflowBinder.BindingException missing) {
                return WorkflowRun.failedAt(plan.id(), executed, total, records.get(records.size() - 1).index(), missing.getMessage(),
                        WorkflowBinder.outputs(plan, state, true), records, ToolError.FAILED, terminalReport(), false);
            }
        }

        private int target(String name) {
            return name.isEmpty() ? -1 : indexByName.get(name);
        }

        private int accept(WorkflowEventObservation.Transition transition) {
            if (transition.captureLocal() != null) {
                state.putLocal(transition.captureLocal(), transition.capture());
            }
            return target(transition.destination());
        }

        private CompletableFuture<WorkflowRun> advance(int previous, int following, int executed) {
            if (following >= 0 && following <= previous) {
                state.discardResultsFrom(following, indexByName);
            }
            // Yield even when a long chain of guards skips every asynchronous action.
            if (++transitions % 32 == 0) {
                return CompletableFuture.completedFuture(following).thenComposeAsync(index -> from(index, executed));
            }
            return from(following, executed);
        }

        /** Where this node sends the run: its own fallback for a linear plan, its routes for a routed one. */
        private int next(WorkflowStep node, int index) {
            if (!node.routed()) {
                int following = index + 1;
                return following < total ? following : -1;
            }
            for (WorkflowRoute route : node.routes()) {
                if (WorkflowBinder.test(route.when(), node, state)) {
                    return target(route.to());
                }
            }
            // The declaration check requires a fallback, so this is only reachable if a plan was built by hand.
            throw new IllegalStateException("node '" + node.name() + "' took no route: its declaration has no fallback");
        }

        private WorkflowRun failed(int index, WorkflowStep node, int executed, String reason) {
            return failed(index, node, executed, reason, ToolError.FAILED);
        }

        private WorkflowRun failed(int index, WorkflowStep node, int executed, String reason, ToolError code) {
            return failed(index, node, executed, reason, code, false);
        }

        private WorkflowRun failed(int index, WorkflowStep node, int executed, String reason, ToolError code,
                                   boolean unconfirmed) {
            runEvents.close();
            records.add(new WorkflowRun.StepRecord(index, node.name(), node.capability(), false, reason));
            return WorkflowRun.failedAt(plan.id(), executed, total, index,
                    describe(index, node, reason), WorkflowBinder.outputs(plan, state, true), records, code,
                    unconfirmed ? null : terminalReport(), unconfirmed);
        }

        private WorkflowRun exhausted(int index, int executed) {
            WorkflowStep node = plan.steps().get(index);
            return failed(index, node, executed, budget.describeExhaustion(),
                    budget.expired() ? ToolError.TIMEOUT : ToolError.FAILED);
        }

        /**
         * The reason this node cannot fit, or null when it can — or when its author never said how long it takes.
         *
         * <p>Only checks a declared estimate. Refusing on the tool's own wait limit would turn "this may take up to
         * seventy seconds" into "this will take seventy seconds", and a block that breaks in two would be refused for
         * a budget it never needed.</p>
         */
        private String doesNotFit(WorkflowStep node) {
            int expected = node.expectedSeconds();
            if (expected <= 0) {
                return null;
            }
            if (node.timeoutSeconds() > 0 && expected > node.timeoutSeconds()) {
                return "expects " + expected + "s, exceeding its node limit of " + node.timeoutSeconds() + "s";
            }
            long left = TimeUnit.NANOSECONDS.toSeconds(budget.remainingNanos());
            if (expected <= left) {
                return null;
            }
            return "expects " + expected + "s, and the run '" + budget.owner()
                    + "' has " + left + "s left";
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
    static String refusalOf(JsonObject answer, Throwable error) {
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
        String code = field(answer, "code", "FAILED");
        String message = field(answer, "message", field(answer, "error", ""));
        return message.isBlank() ? code : code + " " + message;
    }

    private static Throwable unwrap(Throwable failure) {
        Throwable cause = failure;
        while ((cause instanceof CompletionException || cause instanceof ExecutionException)
                && cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        return cause;
    }

    private static String field(JsonObject answer, String name, String fallback) {
        JsonElement value = answer == null ? null : answer.get(name);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : fallback;
    }
}
