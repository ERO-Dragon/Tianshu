package com.rheinmetal.tianshu.api.capability;

import com.rheinmetal.tianshu.api.tool.RunBudget;
import com.rheinmetal.tianshu.api.tool.ToolPolicy;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/** Expands the declarations in one catalogue revision, sharing estimates across plans and repeated steps. */
final class WorkflowBudget {
    private static final int LOOP_ALLOWANCE = 8;
    private static final long COMPLETION_MARGIN_SECONDS = 2L;
    private static final long MAX_SECONDS = TimeUnit.NANOSECONDS.toSeconds(
            Long.MAX_VALUE - TimeUnit.MILLISECONDS.toNanos(ToolPolicy.DEFAULT_TIMEOUT_MILLIS));

    interface Dependency {
        WorkflowDeclaration workflow();

        long timeoutMillis();
    }

    /** Nested plans contribute their work. Only the root adds scheduling slack and a final receipt allowance. */
    record Estimate(int steps, long workSeconds) {
        Duration time() {
            return Duration.ofSeconds(Math.min(MAX_SECONDS, workSeconds * 2L + COMPLETION_MARGIN_SECONDS));
        }

        long callLimitMillis() {
            return time().toMillis() + ToolPolicy.DEFAULT_TIMEOUT_MILLIS;
        }
    }

    private record Level(CapabilityId id, int depth) {
    }

    private final Function<CapabilityId, Dependency> lookup;
    private final Map<Level, Estimate> estimates = new HashMap<>();

    WorkflowBudget(Function<CapabilityId, Dependency> lookup) {
        this.lookup = lookup;
    }

    static RunBudget forPlan(WorkflowDeclaration plan) {
        Estimate estimate = CapabilityCatalog.budgetFor(plan);
        return RunBudget.of(estimate.steps(), estimate.time(), plan.id().toString());
    }

    Estimate estimate(WorkflowDeclaration plan) {
        return estimate(plan, 0);
    }

    private Estimate estimate(WorkflowDeclaration plan, int depth) {
        Level level = new Level(plan.id(), depth);
        Estimate cached = estimates.get(level);
        if (cached != null) {
            return cached;
        }
        long steps = plan.stepCount();
        long stepSeconds = 0L;
        for (var step : plan.steps()) {
            Dependency dependency = lookup.apply(step.capability());
            WorkflowDeclaration child = dependency == null ? null : dependency.workflow();
            long seconds;
            if (child == null) {
                long millis = dependency == null ? CapabilityCatalog.DEFAULT_TIMEOUT_MILLIS : dependency.timeoutMillis();
                seconds = 1L + (millis - 1L) / 1_000L;
            } else if (depth < RunBudget.MAX_DEPTH) {
                Estimate nested = estimate(child, depth + 1);
                steps = Math.min(Integer.MAX_VALUE, steps + nested.steps());
                seconds = nested.workSeconds();
            } else {
                seconds = child.expectedSeconds();
            }
            // costing() is a forecast. Only withTimeout() imposes an earlier deadline.
            seconds = Math.max(seconds, step.expectedSeconds());
            if (step.timeoutSeconds() > 0) {
                seconds = Math.min(seconds, step.timeoutSeconds());
            }
            stepSeconds = Math.min(MAX_SECONDS, stepSeconds + seconds);
        }
        int passes = allowsRevisits(plan) ? LOOP_ALLOWANCE : 1;
        Estimate result = new Estimate((int) Math.min(Integer.MAX_VALUE, steps * passes),
                Math.min(MAX_SECONDS, Math.max(plan.expectedSeconds(), stepSeconds) * passes));
        estimates.put(level, result);
        return result;
    }

    private static boolean allowsRevisits(WorkflowDeclaration plan) {
        if (!plan.events().isEmpty()) {
            return true;
        }
        Map<String, Integer> positions = new HashMap<>();
        for (int index = 0; index < plan.steps().size(); index++) {
            positions.put(plan.steps().get(index).name(), index);
        }
        for (int index = 0; index < plan.steps().size(); index++) {
            var step = plan.steps().get(index);
            Integer fallback = positions.get(step.skipTo());
            if (fallback != null && fallback <= index) {
                return true;
            }
            for (var route : step.routes()) {
                Integer target = positions.get(route.to());
                if (target != null && target <= index) {
                    return true;
                }
            }
        }
        return false;
    }

}
