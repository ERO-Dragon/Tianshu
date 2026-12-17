package com.rheinmetal.tianshu.client.tool;

import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.api.assembly.TianshuRuntimePorts;
import com.rheinmetal.tianshu.api.entity.ActorPosition;
import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.entity.BodyController;
import com.rheinmetal.tianshu.api.entity.EntitySpawnPort;
import com.rheinmetal.tianshu.api.game.ActorStatus;
import com.rheinmetal.tianshu.api.game.ActorStatusPort;
import com.rheinmetal.tianshu.api.tool.TianshuTool;
import com.rheinmetal.tianshu.api.tool.ToolCaller;
import com.rheinmetal.tianshu.api.tool.ToolCategory;
import com.rheinmetal.tianshu.api.tool.ToolContext;
import com.rheinmetal.tianshu.api.tool.ToolError;
import com.rheinmetal.tianshu.api.tool.ToolException;
import com.rheinmetal.tianshu.api.tool.ToolId;
import com.rheinmetal.tianshu.api.tool.ToolPolicy;

import java.lang.reflect.Type;
import java.util.concurrent.CompletableFuture;

/** Allocates a server body under the requesting controller and returns its handle. */
public final class BodySpawnTool implements TianshuTool<BodySpawnTool.Args, BodyView> {

    public static final ToolId ID = ToolId.of("minecraft", "entity.spawn");

    private static final String KINDS = "human, marker, custom when body types are registered, "
            + "or <module>:<name> declared by the requesting module";

    /** Omit the full position to use the requesting player's current location. */
    public record Args(String kind, String dimension, Double x, Double y, Double z) {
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
        // Placing a carrier runs on the world thread and may have to find a safe spot and load its chunk, which the
        // two-second default cannot be expected to cover.
        return ToolPolicy.forCategory(category()).withTimeout(10_000L);
    }

    @Override
    public String description() {
        return "Asks the server for one agent body (" + KINDS + ") beside the requesting player or at coordinates, and "
                + "returns the body to drive: its id, owner, position and capabilities.";
    }

    @Override
    public Type argsType() {
        return Args.class;
    }

    @Override
    public Type resultType() {
        return BodyView.class;
    }

    @Override
    public JsonObject argsSchema() {
        JsonObject properties = new JsonObject();
        properties.add("kind", BodyToolSchemas.text("Body kind: " + KINDS));
        properties.add("dimension", BodyToolSchemas.text(
                "Dimension id, e.g. minecraft:overworld. Give dimension, x, y and z together or omit all four"));
        properties.add("x", BodyToolSchemas.position("World x"));
        properties.add("y", BodyToolSchemas.position("World y"));
        properties.add("z", BodyToolSchemas.position("World z"));
        return BodyToolSchemas.object(properties, "kind");
    }

    @Override
    public CompletableFuture<BodyView> invoke(ToolContext context, Args args) {
        String kind = text(args == null ? null : args.kind());
        if (kind.isEmpty()) {
            return CompletableFuture.failedFuture(new ToolException(ToolError.INVALID_ARGS,
                    "entity.spawn needs a kind: " + KINDS));
        }
        EntitySpawnPort port = TianshuRuntimePorts.find(EntitySpawnPort.class).orElse(null);
        if (port == null) {
            return CompletableFuture.failedFuture(new ToolException(ToolError.UNAVAILABLE,
                    "no authoritative body registry on this side: bodies are created by the server"));
        }
        BodyController controller;
        CompletableFuture<ActorPosition> at;
        try {
            controller = BodyControllers.of(context.caller());
            at = position(args, controller, context.caller());
        } catch (ToolException refusal) {
            return CompletableFuture.failedFuture(refusal);
        }
        return at.thenCompose(position -> port.spawn(controller, kind, position, context.cancellation()))
                .thenApply(BodyView::of);
    }

    private static CompletableFuture<ActorPosition> position(Args args, BodyController controller, ToolCaller caller) {
        if (args.dimension() == null && args.x() == null && args.y() == null && args.z() == null) {
            return besidePlayer(controller, caller);
        }
        String dimension = text(args.dimension());
        if (dimension.isEmpty() || args.x() == null || args.y() == null || args.z() == null) {
            throw new ToolException(ToolError.INVALID_ARGS,
                    "entity.spawn requires dimension, x, y and z together or all four omitted");
        }
        try {
            return CompletableFuture.completedFuture(new ActorPosition(dimension, args.x(), args.y(), args.z()));
        } catch (IllegalArgumentException outOfRange) {
            throw new ToolException(ToolError.INVALID_ARGS, outOfRange.getMessage());
        }
    }

    private static CompletableFuture<ActorPosition> besidePlayer(BodyController controller, ToolCaller caller) {
        if (controller.playerId() == null) {
            return CompletableFuture.failedFuture(new ToolException(ToolError.INVALID_ARGS,
                    "this call has no player to put the body beside: give dimension, x, y and z"));
        }
        ActorStatusPort reader = TianshuRuntimePorts.find(ActorStatusPort.class).orElse(null);
        if (reader == null) {
            return CompletableFuture.failedFuture(new ToolException(ToolError.UNAVAILABLE,
                    "no actor status reader on this side: give dimension, x, y and z"));
        }
        ActorRef player = ActorRef.player(controller.playerId().toString(), caller.operator());
        return reader.status(player).thenApply(BodySpawnTool::positionOf);
    }

    private static ActorPosition positionOf(ActorStatus status) {
        if (!status.read()) {
            throw new ToolException(ToolError.UNAVAILABLE,
                    "the requesting player is not online: give dimension, x, y and z");
        }
        return new ActorPosition(status.dimension(), status.x(), status.y(), status.z());
    }

    private static String text(String value) {
        return value == null ? "" : value.trim();
    }
}
