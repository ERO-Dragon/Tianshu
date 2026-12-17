package com.rheinmetal.tianshu.client.tool;

import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.api.entity.EntityActors;
import com.rheinmetal.tianshu.api.tool.TianshuTool;
import com.rheinmetal.tianshu.api.tool.ToolCategory;
import com.rheinmetal.tianshu.api.tool.ToolContext;
import com.rheinmetal.tianshu.api.tool.ToolId;

import java.lang.reflect.Type;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** Lists the bodies this caller may access. */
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
        return "Lists bodies this caller may access: id, owner, position and available capabilities.";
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
        var bodies = EntityActors.list(context.caller()).stream().map(BodyView::of).toList();
        return CompletableFuture.completedFuture(new Result(bodies));
    }
}
