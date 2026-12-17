package com.rheinmetal.tianshu.client.tool;

import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.api.assembly.TianshuRuntimePorts;
import com.rheinmetal.tianshu.api.entity.BodyController;
import com.rheinmetal.tianshu.api.entity.EntitySpawnPort;
import com.rheinmetal.tianshu.api.tool.TianshuTool;
import com.rheinmetal.tianshu.api.tool.ToolCategory;
import com.rheinmetal.tianshu.api.tool.ToolContext;
import com.rheinmetal.tianshu.api.tool.ToolError;
import com.rheinmetal.tianshu.api.tool.ToolException;
import com.rheinmetal.tianshu.api.tool.ToolId;
import com.rheinmetal.tianshu.api.tool.ToolPolicy;

import java.lang.reflect.Type;
import java.util.concurrent.CompletableFuture;

/**
 * Takes back a body {@link BodySpawnTool} brought in, and its record with it.
 *
 * <p>Allocation is a pair. A module that can only bring a body into the world leaves every body it ever asked for to an
 * operator command, so the one able to create is the one able to remove. The pair also fixes the order: releasing first
 * is how a caller makes sure the next allocation is not a second copy of the body it already had.</p>
 *
 * <p>The carrier is discarded rather than killed — withdrawing one's own NPC is not a player death — so what the body
 * carried does not drop where it stood. A body owned by another module is refused ({@code body.controller.mismatch}),
 * and so is one whose id is not a live body ({@code body.target.required}): "not yours" and "not there" stay two
 * different answers.</p>
 */
public final class BodyReleaseTool implements TianshuTool<BodyReleaseTool.Args, BodyReleaseTool.Result> {

    public static final ToolId ID = ToolId.of("minecraft", "entity.release");

    public record Args(String body) {
    }

    /** What was taken back, so a release cannot be mistaken for a silent no-op. */
    public record Result(String body, boolean released) {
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
    public ToolPolicy policy() {
        // Removing a carrier runs on the world thread; a player body also leaves the player list, which is not instant
        // under load.
        return ToolPolicy.forCategory(category()).withTimeout(10_000L);
    }

    @Override
    public String description() {
        return "Removes a body this caller owns and its record. The carrier is discarded, so what it carried does not "
                + "drop.";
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
        properties.add("body", BodyToolSchemas.text("Agent body id to remove; entity.list reports them"));
        return BodyToolSchemas.object(properties, "body");
    }

    @Override
    public CompletableFuture<Result> invoke(ToolContext context, Args args) {
        String bodyId = args == null || args.body() == null ? "" : args.body().trim();
        if (bodyId.isEmpty()) {
            return CompletableFuture.failedFuture(new ToolException(ToolError.INVALID_ARGS,
                    "entity.release needs the body id: entity.list reports them"));
        }
        EntitySpawnPort port = TianshuRuntimePorts.find(EntitySpawnPort.class).orElse(null);
        if (port == null) {
            return CompletableFuture.failedFuture(new ToolException(ToolError.UNAVAILABLE,
                    "no authoritative body registry on this side: bodies are removed by the server"));
        }
        BodyController controller;
        try {
            controller = BodyControllers.of(context.caller());
        } catch (ToolException refusal) {
            return CompletableFuture.failedFuture(refusal);
        }
        return port.release(controller, bodyId).thenApply(ignored -> new Result(bodyId, true));
    }
}
