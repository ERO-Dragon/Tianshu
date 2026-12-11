package com.rheinmetal.tianshu.client.tool;

import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.api.assembly.TianshuRuntimePorts;
import com.rheinmetal.tianshu.api.entity.BodyInput;
import com.rheinmetal.tianshu.api.entity.EntityActor;
import com.rheinmetal.tianshu.api.entity.EntityActors;
import com.rheinmetal.tianshu.api.entity.EntityCapability;
import com.rheinmetal.tianshu.api.entity.EntityInputPort;
import com.rheinmetal.tianshu.api.tool.TianshuTool;
import com.rheinmetal.tianshu.api.tool.ToolCategory;
import com.rheinmetal.tianshu.api.tool.ToolContext;
import com.rheinmetal.tianshu.api.tool.ToolError;
import com.rheinmetal.tianshu.api.tool.ToolException;
import com.rheinmetal.tianshu.api.tool.ToolId;

import java.lang.reflect.Type;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * The proton layer: hold the keys a player would hold.
 *
 * <p>This is what lets a consumer compose behaviour the platform does not offer — sprint while jumping, creep along an
 * edge, turn without walking. The lease belongs to the platform: a driver that stops renewing is released after a few
 * seconds, so a module that dies mid-sprint cannot leave a body running.</p>
 */
public final class BodyInputTool implements TianshuTool<BodyInputTool.Args, JsonObject> {

    public static final ToolId ID = ToolId.of("minecraft", "entity.input");

    public record Args(String body, Float forward, Float strafe, Float turn,
                       Boolean jump, Boolean sneak, Boolean sprint, Boolean release) {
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
        return "Holds movement input on a body for about two seconds: forward/strafe -1..1, turn -1..1, and the jump, "
                + "sneak and sprint keys. Send release=true to let go immediately. Unlike entity.move this does not know "
                + "where the body is going.";
    }

    @Override
    public Type argsType() {
        return Args.class;
    }

    @Override
    public Type resultType() {
        return JsonObject.class;
    }

    @Override
    public JsonObject argsSchema() {
        JsonObject properties = new JsonObject();
        properties.add("body", BodyToolSchemas.body());
        properties.add("forward", BodyToolSchemas.number("Forward input -1..1"));
        properties.add("strafe", BodyToolSchemas.number("Left/right input -1..1"));
        properties.add("turn", BodyToolSchemas.number("Turn input -1..1, a fraction of a full turn per tick"));
        properties.add("jump", BodyToolSchemas.flag("Hold the jump key"));
        properties.add("sneak", BodyToolSchemas.flag("Hold the sneak key"));
        properties.add("sprint", BodyToolSchemas.flag("Hold the sprint key"));
        properties.add("release", BodyToolSchemas.flag("Let go of everything instead of holding"));
        return BodyToolSchemas.object(properties, "body");
    }

    @Override
    public CompletableFuture<JsonObject> invoke(ToolContext context, Args args) {
        ActorScope scope = ActorScope.body(context.caller(), args == null ? null : args.body());
        if (scope.refusal().isPresent()) {
            return CompletableFuture.failedFuture(scope.refusal().get());
        }
        Optional<ToolException> refusal = scope.capabilityRefusal(EntityCapability.MOVE);
        if (refusal.isPresent()) {
            return CompletableFuture.failedFuture(refusal.get());
        }
        EntityActor body = EntityActors.resolve(scope.actor().id()).orElse(null);
        if (body == null) {
            return CompletableFuture.failedFuture(new ToolException(ToolError.UNAVAILABLE,
                    "agent body " + scope.actor().id() + " is not present"));
        }
        // Same reach as every other body tool: the carrier's own port, which on the client is the remote provider.
        EntityInputPort input = EntityActors.actions(scope.actor().id())
                .flatMap(com.rheinmetal.tianshu.api.entity.EntityActions::input)
                .orElse(null);
        if (input == null) {
            return CompletableFuture.failedFuture(new ToolException(ToolError.UNAVAILABLE,
                    "the carrier of " + scope.actor().id() + " offers no input port"));
        }
        JsonObject answer = new JsonObject();
        if (args != null && Boolean.TRUE.equals(args.release())) {
            input.release(scope.actor());
            answer.addProperty("held", false);
            answer.add("input", inputOf(BodyInput.NEUTRAL));
            return CompletableFuture.completedFuture(answer);
        }
        BodyInput held = new BodyInput(
                clamp(args == null ? null : args.forward()),
                clamp(args == null ? null : args.strafe()),
                clamp(args == null ? null : args.turn()),
                args != null && Boolean.TRUE.equals(args.jump()),
                args != null && Boolean.TRUE.equals(args.sneak()),
                args != null && Boolean.TRUE.equals(args.sprint()));
        input.drive(scope.actor(), held);
        answer.addProperty("held", true);
        answer.addProperty("leaseSeconds", 2);
        answer.add("input", inputOf(held));
        return CompletableFuture.completedFuture(answer);
    }

    private static float clamp(Float value) {
        if (value == null || !Float.isFinite(value)) {
            return 0.0F;
        }
        return Math.max(-1.0F, Math.min(1.0F, value));
    }

    private static JsonObject inputOf(BodyInput input) {
        JsonObject json = new JsonObject();
        json.addProperty("forward", input.forward());
        json.addProperty("strafe", input.strafe());
        json.addProperty("turn", input.turn());
        json.addProperty("jump", input.jump());
        json.addProperty("sneak", input.sneak());
        json.addProperty("sprint", input.sprint());
        return json;
    }

    @Override
    public com.rheinmetal.tianshu.api.tool.ToolPolicy policy() {
        // Short: this is a per-tick verb, and a caller that blocks on it for long is using it as a destination.
        return com.rheinmetal.tianshu.api.tool.ToolPolicy.forCategory(category()).withTimeout(3_000L);
    }
}
