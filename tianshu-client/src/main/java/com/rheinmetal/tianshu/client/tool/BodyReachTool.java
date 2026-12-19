package com.rheinmetal.tianshu.client.tool;

import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.api.entity.BlockTarget;
import com.rheinmetal.tianshu.api.entity.EntityCapability;
import com.rheinmetal.tianshu.api.entity.EntityReachRequest;
import com.rheinmetal.tianshu.api.entity.EntityReachResult;
import com.rheinmetal.tianshu.api.entity.EntityTarget;
import com.rheinmetal.tianshu.api.entity.EntityActors;
import com.rheinmetal.tianshu.api.tool.TianshuTool;
import com.rheinmetal.tianshu.api.tool.ToolCategory;
import com.rheinmetal.tianshu.api.tool.ToolContext;
import com.rheinmetal.tianshu.api.tool.ToolError;
import com.rheinmetal.tianshu.api.tool.ToolException;
import com.rheinmetal.tianshu.api.tool.ToolId;

import java.lang.reflect.Type;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

/** Checks action-specific prerequisites for a body without changing the world. */
public final class BodyReachTool implements TianshuTool<BodyReachTool.Args, EntityReachResult> {

    public static final ToolId ID = ToolId.of("minecraft", "entity.reach");

    public record Args(String body, String action, Integer x, Integer y, Integer z, String dimension,
                       String entity, String itemId) {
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
        return "Checks target availability, distance and action-specific prerequisites for a body action such as "
                + "mining, attacking, placing or interacting. It does not check line of sight. A passing preflight "
                + "does not reserve the target, and the action must recheck the world.";
    }

    @Override
    public Type argsType() {
        return Args.class;
    }

    @Override
    public Type resultType() {
        return EntityReachResult.class;
    }

    @Override
    public JsonObject argsSchema() {
        JsonObject properties = new JsonObject();
        properties.add("body", BodyToolSchemas.body());
        JsonObject action = BodyToolSchemas.text("Action to check: mine, attack, place or interact");
        com.google.gson.JsonArray values = new com.google.gson.JsonArray();
        values.add("mine");
        values.add("attack");
        values.add("place");
        values.add("interact");
        action.add("enum", values);
        properties.add("action", action);
        properties.add("x", BodyToolSchemas.coordinate("Block x"));
        properties.add("y", BodyToolSchemas.coordinate("Block y"));
        properties.add("z", BodyToolSchemas.coordinate("Block z"));
        properties.add("dimension", BodyToolSchemas.dimension());
        properties.add("entity", BodyToolSchemas.text("Target entity UUID for attack"));
        properties.add("itemId", BodyToolSchemas.text("Inventory item id required for placement"));
        return BodyToolSchemas.object(properties, "action");
    }

    @Override
    public CompletableFuture<EntityReachResult> invoke(ToolContext context, Args args) {
        if (args == null || args.action() == null || args.action().isBlank()) {
            return CompletableFuture.failedFuture(new ToolException(ToolError.INVALID_ARGS,
                    "entity.reach requires an action"));
        }
        ActorScope scope = ActorScope.body(context.caller(), args.body());
        if (scope.refusal().isPresent()) {
            return CompletableFuture.failedFuture(scope.refusal().get());
        }
        var body = EntityActors.resolve(scope.actor().id()).orElse(null);
        if (body == null) {
            return CompletableFuture.failedFuture(new ToolException(ToolError.UNAVAILABLE,
                    "agent body " + scope.actor().id() + " is not present"));
        }
        EntityReachRequest request;
        EntityCapability capability;
        try {
            EntityReachRequest.Action action = EntityReachRequest.Action.valueOf(args.action().strip()
                    .toUpperCase(Locale.ROOT));
            capability = switch (action) {
                case MINE -> EntityCapability.MINE;
                case ATTACK -> EntityCapability.ATTACK;
                case PLACE -> EntityCapability.PLACE;
                case INTERACT -> EntityCapability.USE;
            };
            request = switch (action) {
                case ATTACK -> {
                    if (args.entity() == null || args.entity().isBlank()) {
                        throw new IllegalArgumentException("an entity UUID is required for attack");
                    }
                    yield EntityReachRequest.attack(new EntityTarget(args.entity().strip()));
                }
                case PLACE -> EntityReachRequest.place(block(body.position().dimension(), args), args.itemId());
                case MINE -> EntityReachRequest.mine(block(body.position().dimension(), args));
                case INTERACT -> EntityReachRequest.interact(block(body.position().dimension(), args));
            };
        } catch (IllegalArgumentException invalid) {
            return CompletableFuture.failedFuture(new ToolException(ToolError.INVALID_ARGS,
                    "action must be mine, attack, place or interact, with its required target fields"));
        }
        var refusal = scope.capabilityRefusal(capability);
        if (refusal.isPresent()) {
            return CompletableFuture.failedFuture(refusal.get());
        }
        return EntityActors.actions(scope.actor()).reach(request);
    }

    private static BlockTarget block(String defaultDimension, Args args) {
        if (args.x() == null || args.y() == null || args.z() == null) {
            throw new IllegalArgumentException("block coordinates are required");
        }
        String dimension = args.dimension() == null || args.dimension().isBlank()
                ? defaultDimension : args.dimension().strip();
        return new BlockTarget(dimension, args.x(), args.y(), args.z());
    }
}
