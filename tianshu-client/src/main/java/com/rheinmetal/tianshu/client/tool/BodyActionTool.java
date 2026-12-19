package com.rheinmetal.tianshu.client.tool;

import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.api.entity.EntityActors;
import com.rheinmetal.tianshu.api.entity.ItemHoldState;
import com.rheinmetal.tianshu.api.tool.TianshuTool;
import com.rheinmetal.tianshu.api.tool.ToolCategory;
import com.rheinmetal.tianshu.api.tool.ToolContext;
import com.rheinmetal.tianshu.api.tool.ToolId;

import java.lang.reflect.Type;
import java.util.concurrent.CompletableFuture;

/** Read-only observation of the operation slot and the carrier's held-use session. */
public final class BodyActionTool implements TianshuTool<BodyActionTool.Args, BodyActionTool.Result> {
    public static final ToolId ID = ToolId.of("minecraft", "entity.action");

    public record Args(String body) {
    }

    public record Result(String body, BodyOperations.Status operation, ItemHoldState itemHold) {
    }

    @Override
    public ToolId id() {
        return ID;
    }

    @Override
    public ToolCategory category() {
        return ToolCategory.BODY_READ;
    }

    @Override
    public String description() {
        return "Reads the active move, mine or item operation, elapsed time, cancellation state and measured progress "
                + "when available. itemHold describes cross-call support and the current or last held use.";
    }

    @Override
    public Type argsType() {
        return Args.class;
    }

    @Override
    public Type resultType() {
        return Result.class;
    }

    @Override
    public JsonObject argsSchema() {
        JsonObject properties = new JsonObject();
        properties.add("body", BodyToolSchemas.body());
        return BodyToolSchemas.object(properties);
    }

    @Override
    public CompletableFuture<Result> invoke(ToolContext context, Args args) {
        ActorScope scope = ActorScope.body(context.caller(), args == null ? null : args.body());
        if (scope.refusal().isPresent()) {
            return CompletableFuture.failedFuture(scope.refusal().get());
        }
        String body = scope.actor().id();
        return EntityActors.actions(scope.actor()).itemHold()
                .thenApply(hold -> new Result(body, BodyOperations.current(body).orElse(null), hold));
    }
}
