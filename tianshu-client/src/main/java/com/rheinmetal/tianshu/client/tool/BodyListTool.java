package com.rheinmetal.tianshu.client.tool;

import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.api.entity.EntityActor;
import com.rheinmetal.tianshu.api.entity.EntityActors;
import com.rheinmetal.tianshu.api.tool.TianshuTool;
import com.rheinmetal.tianshu.api.tool.ToolCaller;
import com.rheinmetal.tianshu.api.tool.ToolCategory;
import com.rheinmetal.tianshu.api.tool.ToolContext;
import com.rheinmetal.tianshu.api.tool.ToolError;
import com.rheinmetal.tianshu.api.tool.ToolException;
import com.rheinmetal.tianshu.api.tool.ToolId;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** Lists the agent bodies the server currently holds, so a caller can name one it did not spawn itself. */
public final class BodyListTool implements TianshuTool<JsonObject, BodyListTool.Result> {

    public static final ToolId ID = ToolId.of("minecraft", "entity.list");

    public record Result(List<BodyView> bodies) {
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
        return "Lists the agent bodies on the server: id, owner, position and what each can do.";
    }

    @Override
    public Type argsType() {
        return JsonObject.class;
    }

    @Override
    public Type resultType() {
        return Result.class;
    }

    @Override
    public JsonObject argsSchema() {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        schema.add("properties", new JsonObject());
        return schema;
    }

    @Override
    public CompletableFuture<Result> invoke(ToolContext context, JsonObject args) {
        ToolCaller caller = context.caller();
        if (caller.kind() != ToolCaller.Kind.PLAYER && caller.kind() != ToolCaller.Kind.AGENT
                && caller.kind() != ToolCaller.Kind.BODY) {
            return CompletableFuture.failedFuture(new ToolException(ToolError.NO_PERMISSION,
                    "body.list runs for a player, an agent or a body"));
        }
        List<BodyView> rows = new ArrayList<>();
        for (EntityActor body : EntityActors.list()) {
            rows.add(BodyView.of(body));
        }
        return CompletableFuture.completedFuture(new Result(List.copyOf(rows)));
    }
}
