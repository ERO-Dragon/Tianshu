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

/**
 * Asks the server for one agent body and answers with the handle to drive it.
 *
 * <p>The half that was missing: {@code entity.list} could show a body a module had already placed, and every
 * {@code entity.*} action could drive one, but nothing let a caller start from no body at all. This is that call, and it
 * is deliberately one call — it allocates and returns the body's id in one answer, so a caller does not have to spawn
 * and then search the world for what it just made.</p>
 *
 * <p>The server remains the judge of what a kind means and who may use it: a built-in shape ({@code custom},
 * {@code marker}, {@code human}) is available to any caller, while a type declared by a module
 * ({@code <module>:<name>}) is refused unless the caller is that module, because the module id it allocates under is the
 * caller's own ({@link BodyControllers}). Ownership is what makes the body usable at all, so it is decided here and not
 * left to the caller to declare.</p>
 */
public final class BodySpawnTool implements TianshuTool<BodySpawnTool.Args, BodyView> {

    public static final ToolId ID = ToolId.of("minecraft", "entity.spawn");

    /** The shapes every adapter has, plus the one spelling that names a module's own declared type. */
    private static final String KINDS = "custom, marker or human, or <module>:<name> for a type that module declared";

    /**
     * One kind, and either a full set of coordinates or none of them.
     *
     * <p>The triple is all-or-nothing for the same reason {@code entity.item.use}'s is: completing half a position from
     * somewhere else would put the body where nobody named.</p>
     */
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
        properties.add("kind", BodyToolSchemas.text("Body kind: " + KINDS
                + ". A type another module declared is refused: only that module may spawn one"));
        properties.add("dimension", BodyToolSchemas.text(
                "Dimension id for the coordinates, for example minecraft:overworld; required with x, y and z"));
        properties.add("x", BodyToolSchemas.position("World x; give x, y and z together, or none of them"));
        properties.add("y", BodyToolSchemas.position("World y; give x, y and z together, or none of them"));
        properties.add("z", BodyToolSchemas.position("World z; give x, y and z together, or none of them"));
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
        return at.thenCompose(position -> port.spawn(controller, kind, position))
                .thenApply(BodyView::of);
    }

    /**
     * Where the body goes: the coordinates the call named, or the place the requesting player stands.
     *
     * <p>"Beside the player" is the normal case and is read from the authoritative side rather than from a second
     * notion of where the player is, so the body lands where the player will actually be seen to be standing.</p>
     */
    private static CompletableFuture<ActorPosition> position(Args args, BodyController controller, ToolCaller caller) {
        int given = (args.x() == null ? 0 : 1) + (args.y() == null ? 0 : 1) + (args.z() == null ? 0 : 1);
        if (given == 3) {
            String dimension = text(args.dimension());
            if (dimension.isEmpty()) {
                throw new ToolException(ToolError.INVALID_ARGS, "dimension is required with x, y and z");
            }
            try {
                return CompletableFuture.completedFuture(
                        new ActorPosition(dimension, args.x(), args.y(), args.z()));
            } catch (IllegalArgumentException outOfRange) {
                throw new ToolException(ToolError.INVALID_ARGS, outOfRange.getMessage());
            }
        }
        if (given != 0) {
            throw new ToolException(ToolError.INVALID_ARGS,
                    "entity.spawn needs all of x, y and z, or none of them to place the body beside the requesting "
                            + "player");
        }
        return besidePlayer(controller, caller);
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
        return reader.status(player).thenCompose(BodySpawnTool::positionOf);
    }

    /** A player who is not online has no position to stand beside, which is a refusal and not a body at the origin. */
    private static CompletableFuture<ActorPosition> positionOf(ActorStatus status) {
        if (!status.read()) {
            return CompletableFuture.failedFuture(new ToolException(ToolError.UNAVAILABLE,
                    "the requesting player is not online: give dimension, x, y and z"));
        }
        return CompletableFuture.completedFuture(
                new ActorPosition(status.dimension(), status.x(), status.y(), status.z()));
    }

    private static String text(String value) {
        return value == null ? "" : value.trim();
    }
}
