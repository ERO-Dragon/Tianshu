package com.rheinmetal.tianshu.client.tool;

import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.entity.EntityQueryPort;
import com.rheinmetal.tianshu.api.entity.GazeRequest;
import com.rheinmetal.tianshu.api.entity.GazeResult;
import com.rheinmetal.tianshu.api.assembly.TianshuRuntimePorts;
import com.rheinmetal.tianshu.api.tool.TianshuTool;
import com.rheinmetal.tianshu.api.tool.ToolCategory;
import com.rheinmetal.tianshu.api.tool.ToolContext;
import com.rheinmetal.tianshu.api.tool.ToolError;
import com.rheinmetal.tianshu.api.tool.ToolException;
import com.rheinmetal.tianshu.api.tool.ToolId;

import java.lang.reflect.Type;
import java.util.concurrent.CompletableFuture;

/** Reads the first world target in an actor's current view ray. */
public final class BodyGazeTool implements TianshuTool<BodyGazeTool.Args, GazeResult> {

    public static final ToolId ID = ToolId.of("minecraft", "entity.gaze");

    public record Args(String body, int maxDistance) {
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
        return "Reads the first block or pickable entity in an actor's current view direction, including hit point, distance, and capturedAtMillis. Block hits include exact integer block coordinates, and targetId may be empty if the hit type has no registered id. A timestamp of 0 means the provider did not supply one. Returns UNAVAILABLE when the ray enters unloaded chunks or intersects more than 8192 pickable entities.";
    }

    @Override
    public Type argsType() {
        return Args.class;
    }

    @Override
    public Type resultType() {
        return GazeResult.class;
    }

    @Override
    public JsonObject argsSchema() {
        JsonObject properties = new JsonObject();
        properties.add("body", BodyToolSchemas.body());
        properties.add("maxDistance", BodyToolSchemas.integer("Ray length in blocks; defaults to 16 and is capped at 32"));
        return BodyToolSchemas.object(properties);
    }

    @Override
    public CompletableFuture<GazeResult> invoke(ToolContext context, Args args) {
        ActorScope scope = ActorScope.body(context.caller(), args == null ? null : args.body());
        if (scope.refusal().isPresent()) {
            return CompletableFuture.failedFuture(scope.refusal().get());
        }
        int maxDistance = args == null || args.maxDistance() <= 0
                ? (int) GazeRequest.DEFAULT_MAX_DISTANCE
                : Math.min(args.maxDistance(), (int) GazeRequest.MAX_DISTANCE);
        ActorRef actor = scope.actor();
        return TianshuRuntimePorts.find(EntityQueryPort.class)
                .map(port -> port.gaze(actor, new GazeRequest(maxDistance)))
                .orElseGet(() -> CompletableFuture.failedFuture(new ToolException(ToolError.UNAVAILABLE,
                        "gaze sensing is only available on the server")));
    }
}
