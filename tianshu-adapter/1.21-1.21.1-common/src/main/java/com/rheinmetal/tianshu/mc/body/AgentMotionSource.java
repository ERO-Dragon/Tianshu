package com.rheinmetal.tianshu.mc.body;

import com.rheinmetal.tianshu.api.entity.BodyToolException;
import com.rheinmetal.tianshu.api.entity.BodyFailure;
import com.rheinmetal.tianshu.mc.TickAction;
import com.rheinmetal.tianshu.mc.tool.ActionReports;
import com.rheinmetal.tianshu.mc.tool.ToolActor;
import com.rheinmetal.tianshu.mc.tool.ToolActors;

import com.rheinmetal.tianshu.api.entity.ActionOutcome;
import com.rheinmetal.tianshu.api.entity.ActionWaits;
import com.rheinmetal.tianshu.api.entity.ActionResult;
import com.rheinmetal.tianshu.api.entity.ActorPosition;
import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.entity.EntityMotionPort;
import com.rheinmetal.tianshu.api.entity.MoveMode;
import com.rheinmetal.tianshu.api.entity.MoveOptions;
import com.rheinmetal.tianshu.api.entity.MoveResult;
import com.rheinmetal.tianshu.api.assembly.ServerTickPort;
import com.rheinmetal.tianshu.client.tool.BodyOperations;
import com.rheinmetal.tianshu.api.assembly.TianshuRuntimePorts;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.phys.Vec3;

import java.util.concurrent.CompletableFuture;

/**
 * Movement and turning for bodies with a live carrier.
 *
 * <p>Walking uses vanilla navigation and finishes through the server tick port: the future completes when the body
 * arrives, when the path ends short, or when the walk times out — never with a "started" that pretends to be
 * "arrived".</p>
 */
public final class AgentMotionSource implements EntityMotionPort {

    private static final int WALK_TIMEOUT_TICKS = ActionWaits.MOVE.actionTicks();
    /** Same threshold Promaid uses for "she has not moved for 40 ticks": stuck, not slowly progressing. */
    private static final int STALL_TICKS = 40;

    private final MinecraftServer server;
    private final BodyRegistry bodies;

    @Override
    public java.util.Optional<com.rheinmetal.tianshu.api.entity.BodyRoutePort> route() {

        return java.util.Optional.of(new com.rheinmetal.tianshu.api.entity.BodyRoutePort() {
            @Override
            public CompletableFuture<com.rheinmetal.tianshu.api.entity.BodyRoute> plan(ActorRef actor,
                    ActorPosition target, com.rheinmetal.tianshu.api.entity.RouteOptions options) {
                return bodies.planRoute(actor.id(), target,
                        options == null ? com.rheinmetal.tianshu.api.entity.RouteOptions.DEFAULT : options);
            }

            @Override
            public CompletableFuture<Void> follow(ActorRef actor,
                    com.rheinmetal.tianshu.api.entity.BodyRoute route,
                    com.rheinmetal.tianshu.api.entity.RouteOptions options) {
                return bodies.followRoute(actor, route, options);
            }

            @Override
            public java.util.Optional<com.rheinmetal.tianshu.api.entity.BodyRoutePort.Progress> current(ActorRef actor) {
                return bodies.routeProgress(actor.id());
            }

            @Override
            public boolean cancel(ActorRef actor) {
                return bodies.cancelRoute(actor.id());
            }
        });
    }

    public AgentMotionSource(MinecraftServer server, BodyRegistry bodies) {
        this.server = server;
        this.bodies = bodies;
    }

    @Override
    public CompletableFuture<MoveResult> move(ActorRef actor, ActorPosition target, MoveOptions options) {
        return bodies.supplyOnServer(() -> {
            ToolActor holder = ToolActors.resolve(server, actor).orElse(null);
            ActionReports.Capture before = ActionReports.capture(actor, holder);
            BodyRegistry.BodyState body = bodies.state(actor.id()).orElse(null);
            if (body == null || !body.loaded()) {
                return CompletableFuture.completedFuture(new MoveResult(ActionOutcome.REJECTED, current(actor),
                        "the agent body is not present"));
            }
            if (BodyOperations.cancelled(actor.id())) {
                return CompletableFuture.completedFuture(new MoveResult(ActionOutcome.STOPPED, positionOf(body),
                        "the call was cancelled"));
            }
            if (options.mode() != MoveMode.WALK) {
                MoveResult moved = moveNow(body, target, options);
                return CompletableFuture.completedFuture(moved.withReport(ActionReports.exactAfter(actor, holder,
                        before, moved.outcome(), moved.detail())));
            }
            // Register the continuation on the server, including when the walk finishes synchronously.
            return TickAction.<MoveResult>start(server, "walk", result -> {
                if (body.entity() instanceof PathfinderMob walker) {
                    startWalk(actor, body, walker, target, options, result);
                } else {
                    startDrivenWalk(actor, body, target, options, result);
                }
            }).thenApply(moved -> moved.withReport(ActionReports.after(actor, holder, before,
                    moved.outcome(), moved.detail())));
        }).thenCompose(move -> move);
    }

    @Override
    public CompletableFuture<ActionResult> look(ActorRef actor, ActorPosition target) {
        return bodies.supplyOnServer(() -> {
            ToolActor holder = ToolActors.resolve(server, actor).orElse(null);
            ActionReports.Capture before = ActionReports.capture(actor, holder);
            ActionResult result = lookNow(actor, target);
            return result.withReport(ActionReports.exactAfter(actor, holder, before, result.outcome(), result.detail()));
        });
    }

    private static MoveResult moveNow(BodyRegistry.BodyState body, ActorPosition target, MoveOptions options) {
        ActorPosition here = positionOf(body);
        if (options.mode() == MoveMode.FLY) {
            return new MoveResult(ActionOutcome.REJECTED, here, "this body cannot fly");
        }
        if (!here.dimension().equals(target.dimension())) {
            return new MoveResult(ActionOutcome.REJECTED, here, "this body cannot change dimension");
        }
        body.entity().teleportTo(target.x(), target.y(), target.z());
        body.entity().setDeltaMovement(Vec3.ZERO);
        return new MoveResult(ActionOutcome.DONE, positionOf(body), "moved");
    }

    /**
     * A player body's walk: the proton layer instead of vanilla navigation.
     *
     * <p>A player has no {@code PathNavigation} of its own, so {@code move} on a human body is the same two steps any
     * consumer of the route port would take — plan, then follow — with the answer written when the route reports a
     * terminal status. Keeping it here rather than in a second tool means there is one verb for "walk over there" and
     * one place where "there" is decided.</p>
     */
    private void startDrivenWalk(ActorRef actor, BodyRegistry.BodyState body, ActorPosition target,
                                 MoveOptions options, TickAction<MoveResult> result) {
        ActorPosition here = positionOf(body);
        if (!here.dimension().equals(target.dimension())) {
            result.complete(new MoveResult(ActionOutcome.REJECTED, here, "this body cannot change dimension"));
            return;
        }
        ServerTickPort ticks = TianshuRuntimePorts.find(ServerTickPort.class).orElse(null);
        if (ticks == null) {
            result.complete(new MoveResult(ActionOutcome.REJECTED, here,
                    "the server does not offer a tick source"));
            return;
        }
        double arriveRadius = Math.max(0.5D, options.arriveRadius());
        com.rheinmetal.tianshu.api.entity.RouteOptions routeOptions =
                new com.rheinmetal.tianshu.api.entity.RouteOptions(true, arriveRadius);
        // Already on the server thread (this runs inside a tick action), so the registry's "on server" variants are the
        // right ones: hopping again would queue work behind the thread that is waiting for it.
        com.rheinmetal.tianshu.api.entity.BodyRoute route;
        try {
            route = bodies.planRouteOnServer(actor.id(), target, routeOptions);
        } catch (BodyToolException noPath) {
            if (noPath.reason() != BodyFailure.WRONG_TARGET) {
                throw noPath;
            }
            result.complete(new MoveResult(ActionOutcome.REJECTED, here, "no path to the target"));
            return;
        }
        var run = bodies.followRouteOnServer(actor, route, routeOptions);
        result.onClose(() -> bodies.stopPendingMove(body.id(), run));
        Runnable step = new Runnable() {
            private int elapsed;

            @Override
            public void run() {
                // A settled route wins over a later cancellation request.
                switch (bodies.moveStatus(body.id(), run)) {
                    case ARRIVED -> finish(ActionOutcome.DONE, "walked");
                    case FAILED -> finish(ActionOutcome.REJECTED, "no path to the target");
                    case CANCELLED -> finish(ActionOutcome.STOPPED, "the walk was cancelled");
                    case FOLLOWING -> {
                        if (BodyOperations.cancelled(actor.id())) {
                            finish(ActionOutcome.STOPPED, "the call was cancelled");
                        } else if (++elapsed >= WALK_TIMEOUT_TICKS) {
                            finish(ActionOutcome.TIMED_OUT, "the walk timed out");
                        } else {
                            result.next(ticks, this);
                        }
                    }
                }
            }

            private void finish(ActionOutcome outcome, String detail) {
                // The route is left readable on purpose: a terminal status is evidence, and the next move replaces it.
                result.complete(new MoveResult(outcome, positionOf(body), detail));
            }
        };
        result.next(ticks, step);
    }

    /** Starts vanilla navigation and completes when the walk settles. */
    private void startWalk(ActorRef actor, BodyRegistry.BodyState body, PathfinderMob walker,
                           ActorPosition target, MoveOptions options, TickAction<MoveResult> result) {
        ActorPosition here = positionOf(body);
        if (!here.dimension().equals(target.dimension())) {
            result.complete(new MoveResult(ActionOutcome.REJECTED, here, "this body cannot change dimension"));
            return;
        }
        ServerTickPort ticks = TianshuRuntimePorts.find(ServerTickPort.class).orElse(null);
        if (ticks == null) {
            result.complete(new MoveResult(ActionOutcome.REJECTED, here,
                    "the server does not offer a tick source"));
            return;
        }
        double arriveRadius = Math.max(0.5D, options.arriveRadius());
        double arriveSquared = arriveRadius * arriveRadius;
        if (walker.position().distanceToSqr(target.x(), target.y(), target.z()) <= arriveSquared) {
            // "Already there" still has to be true when the answer is written: a body that was mid-path when the call
            // arrived keeps walking and the caller reads it somewhere else. Settle it, then measure again.
            stopMotion(walker);
            double settled = Math.sqrt(walker.position().distanceToSqr(target.x(), target.y(), target.z()));
            result.complete(new MoveResult(settled <= arriveRadius ? ActionOutcome.DONE : ActionOutcome.REJECTED,
                    new ActorPosition(walker.level().dimension().location().toString(),
                            walker.getX(), walker.getY(), walker.getZ()),
                    settled <= arriveRadius ? "walked" : "the body moved off the target before the answer"));
            return;
        }
        PathNavigation navigation = walker.getNavigation();
        result.onClose(navigation::stop);
        // Vanilla's coordinate overload accepts a path ending one block short, including the starting block.
        var destination = net.minecraft.core.BlockPos.containing(target.x(), target.y(), target.z());
        var path = navigation.createPath(destination, 0);
        if (path == null || !navigation.moveTo(path, 1.0D)) {
            // A carrier can be a PathfinderMob and still have no usable navigator: a declared body type that never
            // installed one answers every request with "no path", including a two-block walk on flat ground. The
            // world is not out of paths in that case, so plan and follow the route the way every other body walks
            // it instead of reporting a failure the world does not support.
            try {
                startDrivenWalk(actor, body, target, options, result);
            } catch (RuntimeException refused) {
                // The route port can refuse the body as well; that answer still has to reach the caller as a result
                // rather than as an exception out of a tick action.
                result.complete(new MoveResult(ActionOutcome.REJECTED, here, refused.getMessage()));
            }
            return;
        }
        Runnable step = new Runnable() {
            private int elapsed;
            private double anchorX = walker.getX();
            private double anchorY = walker.getY();
            private double anchorZ = walker.getZ();
            private int idle;

            @Override
            public void run() {
                if (walker.isRemoved()) {
                    finish(ActionOutcome.REJECTED, "the body disappeared");
                    return;
                }
                if (BodyOperations.cancelled(actor.id())) {
                    finish(ActionOutcome.STOPPED, "the call was cancelled");
                    return;
                }
                double movedX = walker.getX() - anchorX;
                double movedY = walker.getY() - anchorY;
                double movedZ = walker.getZ() - anchorZ;
                if (movedX * movedX + movedY * movedY + movedZ * movedZ > 0.0025D) {
                    anchorX = walker.getX();
                    anchorY = walker.getY();
                    anchorZ = walker.getZ();
                    idle = 0;
                } else if (++idle >= STALL_TICKS) {
                    finish(ActionOutcome.REJECTED, "the walk stalled");
                    return;
                }
                if (walker.position().distanceToSqr(target.x(), target.y(), target.z()) <= arriveSquared) {
                    finish(ActionOutcome.DONE, "walked");
                    return;
                }
                if (navigation.isDone()) {
                    var feet = walker.blockPosition();
                    boolean overTarget = feet.getX() == destination.getX() && feet.getZ() == destination.getZ();
                    if (!overTarget) {
                        // Vanilla's pathfinder stops on the last block it can stand on, which for a diagonal or
                        // cramped target is a neighbour of the requested one. Rejecting there would report "no walk"
                        // for a body that is one step away, so the last step is walked directly and the loop above
                        // decides whether it arrived.
                        int dx = Math.abs(feet.getX() - destination.getX());
                        int dz = Math.abs(feet.getZ() - destination.getZ());
                        int dy = Math.abs(feet.getY() - destination.getY());
                        if (dx > 1 || dz > 1 || dy > 1) {
                            finish(ActionOutcome.REJECTED,
                                    "the path ended at " + walker.blockPosition() + " short of " + destination);
                            return;
                        }
                    } else if (walker.onGround() && feet.getY() != destination.getY()) {
                        finish(ActionOutcome.REJECTED,
                                "the path ended at " + walker.blockPosition() + " short of " + destination);
                        return;
                    }
                    // Navigation finishes at a block waypoint. The caller requested a position inside that block.
                    walker.getMoveControl().setWantedPosition(target.x(), target.y(), target.z(), 1.0D);
                }
                if (++elapsed >= WALK_TIMEOUT_TICKS) {
                    finish(ActionOutcome.TIMED_OUT, "the walk timed out");
                    return;
                }
                result.next(ticks, this);
            }

            private void finish(ActionOutcome outcome, String detail) {
                // The answer and the world have to agree at the moment of answering. Two things broke that:
                // the reported position came from the registry (fixed below by measuring the walker), and the body kept
                // being pushed toward the target after the outcome was decided — `navigation.stop()` only ran when the
                // action closed, so a caller reading the body right afterwards saw where it had drifted to, not where
                // the walk stopped. So: stop the motion the walk started, then measure, and refuse to call an arrival an
                // arrival that cannot be measured now.
                stopMotion(walker);
                double distance = Math.sqrt(walker.position().distanceToSqr(target.x(), target.y(), target.z()));
                ActionOutcome settled = outcome;
                String why = detail;
                if (outcome == ActionOutcome.DONE && distance > arriveRadius) {
                    settled = ActionOutcome.REJECTED;
                    why = "stopped " + String.format(java.util.Locale.ROOT, "%.2f", distance)
                            + " blocks short of the target";
                }
                result.complete(new MoveResult(settled,
                        new ActorPosition(walker.level().dimension().location().toString(),
                                walker.getX(), walker.getY(), walker.getZ()),
                        why));
            }
        };
        result.next(ticks, step);
    }

    /** Stops whatever is still moving the body, so the answer is measured on a body that has settled. */
    private static void stopMotion(PathfinderMob walker) {
        walker.getNavigation().stop();
        walker.getMoveControl().setWantedPosition(walker.getX(), walker.getY(), walker.getZ(), 0.0D);
        walker.setDeltaMovement(Vec3.ZERO);
    }

    private ActionResult lookNow(ActorRef actor, ActorPosition target) {
        BodyRegistry.BodyState body = bodies.state(actor.id()).orElse(null);
        if (body == null || !body.loaded()) {
            return ActionResult.rejected("the agent body is not present");
        }
        if (!positionOf(body).dimension().equals(target.dimension())) {
            return ActionResult.rejected("the target is in another dimension");
        }
        Vec3 eye = body.entity().getEyePosition();
        double dx = target.x() - eye.x;
        double dy = target.y() - eye.y;
        double dz = target.z() - eye.z;
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float) (Mth.atan2(dz, dx) * (180.0 / Math.PI)) - 90.0F;
        float pitch = (float) -(Mth.atan2(dy, horizontal) * (180.0 / Math.PI));
        body.entity().setYRot(yaw);
        body.entity().setXRot(pitch);
        if (body.entity() instanceof LivingEntity living) {
            living.setYHeadRot(yaw);
        }
        return ActionResult.done("facing " + Math.round(target.x()) + " " + Math.round(target.y()) + " "
                + Math.round(target.z()));
    }

    private ActorPosition current(ActorRef actor) {
        return bodies.state(actor.id())
                .map(AgentMotionSource::positionOf)
                .orElse(new ActorPosition("minecraft:overworld", 0, 0, 0));
    }

    private static ActorPosition positionOf(BodyRegistry.BodyState body) {
        Vec3 at = body.position();
        return new ActorPosition(body.dimensionId(), at.x, at.y, at.z);
    }
}
