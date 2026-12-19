package com.rheinmetal.tianshu.client.tool;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.api.entity.EntityActors;
import com.rheinmetal.tianshu.api.entity.ItemHoldState;
import com.rheinmetal.tianshu.api.tool.TianshuTool;
import com.rheinmetal.tianshu.api.tool.ToolCategory;
import com.rheinmetal.tianshu.api.tool.ToolContext;
import com.rheinmetal.tianshu.api.tool.ToolError;
import com.rheinmetal.tianshu.api.tool.ToolException;
import com.rheinmetal.tianshu.api.tool.ToolId;

import java.lang.reflect.Type;
import java.util.concurrent.CompletableFuture;

/** Writes only. A workflow can observe a hold through the read-only entity.action tool. */
public final class BodyItemHoldTool implements TianshuTool<BodyItemHoldTool.Args, ItemHoldState> {
    public static final ToolId ID = ToolId.of("minecraft", "entity.item.hold");

    public record Args(String body, String action, String sessionId) {
    }

    @Override
    public ToolId id() {
        return ID;
    }

    @Override
    public ToolCategory category() {
        return ToolCategory.BODY_WRITE;
    }

    @Override
    public String description() {
        return "Starts using a held item across calls. Check entity.action for support and session state. "
                + "Release to trigger the item's effect, or cancel without releasing.";
    }

    @Override
    public Type argsType() {
        return Args.class;
    }

    @Override
    public Type resultType() {
        return ItemHoldState.class;
    }

    @Override
    public JsonObject argsSchema() {
        JsonObject properties = new JsonObject();
        properties.add("body", BodyToolSchemas.body());
        JsonObject action = BodyToolSchemas.text("Start on the active hotbar slot, release or cancel");
        JsonArray choices = new JsonArray();
        choices.add("start");
        choices.add("release");
        choices.add("cancel");
        action.add("enum", choices);
        properties.add("action", action);
        properties.add("sessionId", BodyToolSchemas.text("Use the id returned by start for release or cancel only"));
        return BodyToolSchemas.object(properties, "action");
    }

    @Override
    public CompletableFuture<ItemHoldState> invoke(ToolContext context, Args args) {
        ActorScope scope = ActorScope.body(context.caller(), args == null ? null : args.body());
        if (scope.refusal().isPresent()) {
            return CompletableFuture.failedFuture(scope.refusal().get());
        }
        var actions = EntityActors.actions(scope.actor());
        String action = args == null ? null : args.action();
        if ("start".equals(action) && args.sessionId() == null) {
            return actions.startItemHold();
        }
        if ("release".equals(action) || "cancel".equals(action)) {
            return actions.endItemHold(args.sessionId(), "release".equals(action));
        }
        return CompletableFuture.failedFuture(new ToolException(ToolError.INVALID_ARGS,
                "use start without sessionId, or release/cancel with the sessionId returned by start"));
    }
}
