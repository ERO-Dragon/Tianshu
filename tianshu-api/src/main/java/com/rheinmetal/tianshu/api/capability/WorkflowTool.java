package com.rheinmetal.tianshu.api.capability;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.tool.TianshuTool;
import com.rheinmetal.tianshu.api.tool.ToolCategory;
import com.rheinmetal.tianshu.api.tool.ToolContext;
import com.rheinmetal.tianshu.api.tool.ToolId;
import com.rheinmetal.tianshu.api.tool.ToolPermission;
import com.rheinmetal.tianshu.api.tool.ToolPolicy;
import com.rheinmetal.tianshu.api.tool.RunBudget;
import com.rheinmetal.tianshu.api.tool.ToolSide;
import com.rheinmetal.tianshu.api.tool.ToolError;
import com.rheinmetal.tianshu.api.tool.ToolException;

import java.lang.reflect.Type;
import java.util.concurrent.CompletableFuture;

/**
 * The model-facing handle of a published workflow: one named tool, one call, several steps.
 *
 * <p>This is what keeps the tool surface honest. A workflow appears in the tool list under the id its provider gave it
 * ({@code modA:mine-vein}) — not under a generic "run a workflow" entry — and calling it produces exactly one model
 * round trip, which is the only reason a workflow is worth publishing instead of letting the model drive the steps.</p>
 *
 * <p>The tool is a thin adapter: the run itself belongs to {@link WorkflowExecutor}, so the capability-table route and
 * this route cannot drift apart.</p>
 */
final class WorkflowTool implements TianshuTool<JsonObject, JsonObject> {

    private final WorkflowDeclaration plan;
    private final ToolPermission permission;

    private final ToolSide side;

    WorkflowTool(WorkflowDeclaration plan, ToolPermission permission, ToolSide side) {
        this.plan = plan;
        this.permission = permission;
        this.side = side;
    }

    WorkflowDeclaration declaration() {
        return plan;
    }

    @Override
    public ToolId id() {
        return ToolId.of(plan.id().namespace(), plan.id().name());
    }

    @Override
    public ToolSide executionSide() {
        return side;
    }

    @Override
    public ToolCategory category() {
        if (plan.actorKind() == ActorRef.Kind.BODY) {
            return plan.changesWorld() ? ToolCategory.BODY_WRITE : ToolCategory.BODY_READ;
        }
        return plan.changesWorld() ? ToolCategory.SERVER_WRITE : ToolCategory.SERVER_READ;
    }

    @Override
    public ToolPolicy policy() {
        // The tier decides the switch here too: a plan that stays inside survival is on, one that reaches for FULL
        // is off until an operator opens it. The declarer may still tighten the permission.
        return TianshuTool.super.policy().withPermission(permission).withTimeout(WorkflowBudget.timeFor(plan).toMillis());
    }

    @Override
    public String description() {
        return plan.description() + " (" + plan.stepCount() + " steps, about " + plan.expectedSeconds() + "s"
                + (plan.inputList().isEmpty() ? "" : ", takes " + plan.inputList().size() + " input(s)")
                + (plan.changesWorld() ? ", changes the world" : "") + ")";
    }

    /**
     * The arguments the workflow accepts, generated from its own declaration.
     *
     * <p>This is the reason an input is written down once: a workflow whose schema is hand-written is a workflow whose
     * schema and runtime disagree eventually, and the model pays for that in refusals it cannot explain.</p>
     */
    @Override
    public JsonObject argsSchema() {
        return plan.argsSchema();
    }

    @Override
    public JsonElement normalizeArgs(JsonElement args) {
        if (!args.isJsonObject()) {
            return args;
        }
        try {
            return WorkflowBinder.bindInputs(plan, args.getAsJsonObject());
        } catch (WorkflowBinder.BindingException invalid) {
            throw new ToolException(ToolError.INVALID_ARGS, invalid.getMessage());
        }
    }

    @Override
    public Type argsType() {
        return JsonObject.class;
    }

    @Override
    public Type resultType() {
        return JsonObject.class;
    }

    @Override
    public CompletableFuture<JsonObject> invoke(ToolContext context, JsonObject args) {
        // A workflow called as a node of another run spends that run's steps; called on its own it opens its own
        // account. The one thing it cannot do is start a fresh account inside someone else's run.
        var budget = context.budget();
        if (budget.isUnlimited()) {
            return WorkflowExecutor.run(plan, args, context.caller(), context.side(), context.cancellation())
                    .thenApply(WorkflowTool::resultOf);
        }
        var nested = budget.enter();
        if (nested == null) {
            return CompletableFuture.failedFuture(new ToolException(ToolError.FAILED,
                    plan.id() + " cannot nest deeper than " + RunBudget.MAX_DEPTH + " runs"));
        }
        return WorkflowExecutor.run(plan, args, context.caller(), context.side(), context.cancellation(), nested)
                .thenApply(WorkflowTool::resultOf);
    }

    private static JsonObject resultOf(WorkflowRun run) {
        if (!run.ok()) {
            throw new ToolException(run.errorCode(),
                    run.workflow() + " " + run.failure());
        }
        JsonObject result = new JsonObject();
        result.addProperty("workflow", run.workflow().toString());
        result.addProperty("executedSteps", run.executedSteps());
        result.addProperty("totalSteps", run.totalSteps());
        if (run.cancelled()) {
            result.addProperty("cancelled", true);
        }
        result.add("outputs", run.outputs());
        JsonArray nodes = new JsonArray();
        for (WorkflowRun.StepRecord record : run.records()) {
            JsonObject node = new JsonObject();
            node.addProperty("node", record.node());
            node.addProperty("capability", record.capability().toString());
            node.addProperty("ok", record.ok());
            node.addProperty("exit", record.exit().name());
            if (!record.detail().isBlank()) {
                node.addProperty("detail", record.detail());
            }
            nodes.add(node);
        }
        result.add("nodes", nodes);
        result.addProperty("text", run.workflow() + (run.cancelled() ? " " + run.failure()
                : " finished in " + run.executedSteps() + " steps"));
        return result;
    }
}
