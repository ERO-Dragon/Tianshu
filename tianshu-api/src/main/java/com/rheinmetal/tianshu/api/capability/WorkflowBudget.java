package com.rheinmetal.tianshu.api.capability;

import com.rheinmetal.tianshu.api.tool.RunBudget;
import com.rheinmetal.tianshu.api.tool.ToolId;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

/** Sizes the root budget from the declarations currently installed, before any node is dispatched. */
final class WorkflowBudget {
    private static final int LOOP_ALLOWANCE = 8;

    private WorkflowBudget() {
    }

    static Duration timeFor(WorkflowDeclaration plan) {
        return Duration.ofSeconds(Math.max(1L, plan.expectedSeconds() * 2L));
    }

    static RunBudget forPlan(WorkflowDeclaration plan) {
        return RunBudget.of(estimate(plan, 0, new HashMap<>()), timeFor(plan), plan.id().toString());
    }

    private record Level(CapabilityId id, int depth) {}

    private static int estimate(WorkflowDeclaration plan, int depth, Map<Level, Integer> estimates) {
        Level level = new Level(plan.id(), depth);
        Integer cached = estimates.get(level);
        if (cached != null) {
            return cached;
        }
        long count = plan.stepCount();
        boolean allowsRevisits = !plan.events().isEmpty();
        for (var step : plan.steps()) {
            allowsRevisits |= step.routed() || !step.skipTo().isEmpty();
            if (depth < RunBudget.MAX_DEPTH) {
                var id = step.capability();
                var entry = CapabilityCatalog.registeredTool(ToolId.of(id.namespace(), id.name()));
                if (entry != null && entry.tool() instanceof WorkflowTool workflow) {
                    count = Math.min(Integer.MAX_VALUE, count + estimate(workflow.declaration(), depth + 1, estimates));
                }
            }
        }
        int steps = (int) Math.min(Integer.MAX_VALUE, allowsRevisits ? count * LOOP_ALLOWANCE : count);
        estimates.put(level, steps);
        return steps;
    }
}
