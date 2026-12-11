package com.rheinmetal.tianshu.client.tool;

import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.api.assembly.TianshuRuntimePorts;
import com.rheinmetal.tianshu.api.entity.ActorPosition;
import com.rheinmetal.tianshu.api.entity.BodyInput;
import com.rheinmetal.tianshu.api.entity.BodyRoute;
import com.rheinmetal.tianshu.api.entity.BodyRoutePort;
import com.rheinmetal.tianshu.api.entity.EntityActor;
import com.rheinmetal.tianshu.api.entity.EntityActions;
import com.rheinmetal.tianshu.api.entity.EntityActors;
import com.rheinmetal.tianshu.api.entity.EntityCapability;
import com.rheinmetal.tianshu.api.entity.EntityMotionPort;
import com.rheinmetal.tianshu.api.entity.RouteOptions;
import com.rheinmetal.tianshu.api.entity.RouteStep;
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
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * The route layer: plan a route, read it, hand one in, stop it.
 *
 * <p>{@code entity.move} answers "walk over there"; this answers "how would it get there, and can I see or change the
 * steps". The route is plain data — coordinates plus what each step is — so a consumer can splice, cut short or build
 * one itself, then hand it back for the platform to execute.</p>
 */
public final class BodyRouteTool implements TianshuTool<BodyRouteTool.Args, JsonObject> {

    public static final ToolId ID = ToolId.of("minecraft", "entity.route");

    /**
     * One tool with an action, not four tools: every action is a read or a write on the same object, and four ids would
     * let a switch turn "plan" off while leaving "follow" on, which is not a state anyone means to create.
     */
    public record Args(String body, String action, Double x, Double y, Double z, String dimension,
                       JsonArray nodes, Boolean jump, Double tolerance) {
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
        return "Works with a body's route: plan to a position, read the route being walked, follow a route the caller "
                + "built, or cancel. Each node carries the step that reaches it (walk, jump, drop, swim).";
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
        JsonObject action = BodyToolSchemas.text("What to do: plan, current, follow or cancel");
        JsonArray actions = new JsonArray();
        for (Action value : Action.values()) {
            actions.add(value.name().toLowerCase(Locale.ROOT));
        }
        action.add("enum", actions);
        properties.add("action", action);
        properties.add("x", BodyToolSchemas.position("Target x, for plan"));
        properties.add("y", BodyToolSchemas.position("Target y, for plan"));
        properties.add("z", BodyToolSchemas.position("Target z, for plan"));
        properties.add("dimension", BodyToolSchemas.dimension());
        properties.add("nodes", nodesSchema());
        properties.add("jump", BodyToolSchemas.flag("Whether a step up may be jumped; defaults to true"));
        properties.add("tolerance", BodyToolSchemas.number("How close counts as reached; defaults to 0.8"));
        return BodyToolSchemas.object(properties, "body", "action");
    }

    private static JsonObject nodesSchema() {
        JsonObject node = new JsonObject();
        node.addProperty("type", "object");
        JsonObject properties = new JsonObject();
        properties.add("x", BodyToolSchemas.number("Node x"));
        properties.add("y", BodyToolSchemas.number("Node y"));
        properties.add("z", BodyToolSchemas.number("Node z"));
        JsonObject step = BodyToolSchemas.text("How the node is reached; defaults to walk");
        JsonArray steps = new JsonArray();
        for (RouteStep value : RouteStep.values()) {
            steps.add(value.name().toLowerCase(Locale.ROOT));
        }
        step.add("enum", steps);
        properties.add("step", step);
        node.add("properties", properties);
        JsonArray required = new JsonArray();
        required.add("x");
        required.add("y");
        required.add("z");
        node.add("required", required);
        JsonObject array = new JsonObject();
        array.addProperty("type", "array");
        array.addProperty("description", "Waypoints for follow; omit to plan to x/y/z first");
        array.add("items", node);
        return array;
    }

    private enum Action {
        PLAN, CURRENT, FOLLOW, CANCEL
    }

    @Override
    public CompletableFuture<JsonObject> invoke(ToolContext context, Args args) {
        ActorScope scope = ActorScope.body(context.caller(), args == null ? null : args.body());
        if (scope.refusal().isPresent()) {
            return CompletableFuture.failedFuture(scope.refusal().get());
        }
        if (args == null || args.action() == null || args.action().isBlank()) {
            return CompletableFuture.failedFuture(new ToolException(ToolError.INVALID_ARGS,
                    "entity.route needs an action: plan, current, follow or cancel"));
        }
        EntityActor body = EntityActors.resolve(scope.actor().id()).orElse(null);
        if (body == null) {
            return CompletableFuture.failedFuture(new ToolException(ToolError.UNAVAILABLE,
                    "agent body " + scope.actor().id() + " is not present"));
        }
        Optional<ToolException> refusal = scope.capabilityRefusal(EntityCapability.MOVE);
        if (refusal.isPresent()) {
            return CompletableFuture.failedFuture(refusal.get());
        }
        // The carrier's own port, reached the way every other body tool reaches its carrier: on the client this resolves
        // to the remote provider instead of the local one, so the tool reads the same on both sides.
        BodyRoutePort routes = EntityActors.actions(scope.actor().id())
                .flatMap(EntityActions::motion)
                .flatMap(EntityMotionPort::route)
                .orElse(null);
        if (routes == null) {
            return CompletableFuture.failedFuture(new ToolException(ToolError.UNAVAILABLE,
                    "the carrier of " + scope.actor().id() + " offers no route port"));
        }
        Action action;
        try {
            action = Action.valueOf(args.action().trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException unknown) {
            return CompletableFuture.failedFuture(new ToolException(ToolError.INVALID_ARGS,
                    "unknown route action: " + args.action()));
        }
        RouteOptions options = routeOptions(args);
        return switch (action) {
            case PLAN -> plan(scope, routes, args, body, options);
            case CURRENT -> CompletableFuture.completedFuture(progressOf(routes, scope.actor(), body));
            case FOLLOW -> follow(scope, routes, args, body, options);
            case CANCEL -> {
                routes.cancel(scope.actor());
                JsonObject answer = new JsonObject();
                answer.addProperty("cancelled", true);
                yield CompletableFuture.completedFuture(answer);
            }
        };
    }

    private CompletableFuture<JsonObject> plan(ActorScope scope, BodyRoutePort routes, Args args, EntityActor body,
                                               RouteOptions options) {
        if (args.x() == null || args.y() == null || args.z() == null) {
            return CompletableFuture.failedFuture(new ToolException(ToolError.INVALID_ARGS,
                    "planning a route needs x, y and z"));
        }
        ActorPosition target = BodyTargets.position(
                BodyTargets.dimension(args.dimension(), body.position().dimension()),
                args.x(), args.y(), args.z());
        return routes.plan(scope.actor(), target, options).thenApply(route -> {
            JsonObject answer = new JsonObject();
            answer.addProperty("planned", true);
            answer.add("route", routeJson(route));
            return answer;
        });
    }

    private CompletableFuture<JsonObject> follow(ActorScope scope, BodyRoutePort routes, Args args, EntityActor body,
                                                 RouteOptions options) {
        BodyRoute route = args.nodes() == null || args.nodes().isEmpty()
                ? null
                : callerRoute(args, body);
        if (route == null) {
            if (args.x() == null || args.y() == null || args.z() == null) {
                return CompletableFuture.failedFuture(new ToolException(ToolError.INVALID_ARGS,
                        "following a route needs either nodes or a target to plan first"));
            }
            ActorPosition target = BodyTargets.position(
                    BodyTargets.dimension(args.dimension(), body.position().dimension()),
                    args.x(), args.y(), args.z());
            return routes.plan(scope.actor(), target, options)
                    .thenCompose(planned -> routes.follow(scope.actor(), planned, options))
                    .thenApply(ignored -> progressOf(routes, scope.actor(), body));
        }
        return routes.follow(scope.actor(), route, options)
                .thenApply(ignored -> progressOf(routes, scope.actor(), body));
    }

    /** Reads the caller's own waypoints; a malformed one is refused rather than silently dropped. */
    private BodyRoute callerRoute(Args args, EntityActor body) {
        String dimension = BodyTargets.dimension(args.dimension(), body.position().dimension());
        List<BodyRoute.RouteNode> nodes = new ArrayList<>();
        for (var element : args.nodes()) {
            if (!element.isJsonObject()) {
                throw new ToolException(ToolError.INVALID_ARGS, "route nodes must be objects");
            }
            JsonObject node = element.getAsJsonObject();
            nodes.add(new BodyRoute.RouteNode(
                    node.get("x").getAsDouble(), node.get("y").getAsDouble(), node.get("z").getAsDouble(),
                    stepOf(node.has("step") ? node.get("step").getAsString() : null)));
        }
        return new BodyRoute(dimension, nodes);
    }

    private static RouteStep stepOf(String name) {
        if (name == null || name.isBlank()) {
            return RouteStep.WALK;
        }
        try {
            return RouteStep.valueOf(name.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException unknown) {
            throw new ToolException(ToolError.INVALID_ARGS, "unknown route step: " + name);
        }
    }

    private static RouteOptions routeOptions(Args args) {
        double tolerance = args.tolerance() == null ? RouteOptions.DEFAULT.tolerance() : args.tolerance();
        if (!Double.isFinite(tolerance) || tolerance <= 0.0D) {
            throw new ToolException(ToolError.INVALID_ARGS, "tolerance must be positive: " + tolerance);
        }
        return new RouteOptions(args.jump() == null || args.jump(), tolerance);
    }

    private static JsonObject progressOf(BodyRoutePort routes, com.rheinmetal.tianshu.api.entity.ActorRef actor,
                                         EntityActor body) {
        JsonObject answer = new JsonObject();
        var progress = routes.current(actor);
        if (progress.isEmpty()) {
            answer.addProperty("walking", false);
            answer.add("route", JsonNull.INSTANCE);
            return answer;
        }
        BodyRoutePort.Progress value = progress.get();
        answer.addProperty("walking", value.status().name().toLowerCase(Locale.ROOT));
        answer.addProperty("node", value.node());
        answer.addProperty("nodes", value.route().nodes().size());
        answer.add("route", routeJson(value.route()));
        return answer;
    }

    private static JsonObject routeJson(BodyRoute route) {
        JsonObject json = new JsonObject();
        json.addProperty("dimension", route.dimension());
        JsonArray nodes = new JsonArray();
        for (BodyRoute.RouteNode node : route.nodes()) {
            JsonObject one = new JsonObject();
            one.addProperty("x", node.x());
            one.addProperty("y", node.y());
            one.addProperty("z", node.z());
            one.addProperty("step", node.step().name().toLowerCase(Locale.ROOT));
            nodes.add(one);
        }
        json.add("nodes", nodes);
        return json;
    }

    @Override
    public com.rheinmetal.tianshu.api.tool.ToolPolicy policy() {
        return com.rheinmetal.tianshu.api.tool.ToolPolicy.forCategory(category()).withTimeout(35_000L);
    }
}