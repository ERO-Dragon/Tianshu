package com.rheinmetal.tianshu.mc.body;

import com.rheinmetal.tianshu.mc.TickAction;

import com.rheinmetal.tianshu.api.entity.ActionOutcome;
import com.rheinmetal.tianshu.api.entity.ActionResult;
import com.rheinmetal.tianshu.api.entity.ActorPosition;
import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.entity.EntityMotionPort;
import com.rheinmetal.tianshu.api.entity.MoveMode;
import com.rheinmetal.tianshu.api.entity.MoveOptions;
import com.rheinmetal.tianshu.api.entity.MoveResult;
import com.rheinmetal.tianshu.api.assembly.ServerTickPort;
import com.rheinmetal.tianshu.api.tool.ToolError;
import com.rheinmetal.tianshu.api.tool.ToolException;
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
 * The 1.21.1 motion: teleport and turn for every carrier, plus real walking for the {@code WALKER} carrier.
 *
 * <p>Walking uses vanilla navigation and finishes through the server tick port: the future completes when the body
 * arrives, when the path ends short, or when the walk times out — never with a "started" that pretends to be
 * "arrived".</p>
 */
public final class AgentMotionSource implements EntityMotionPort {

    private static final int WALK_TIMEOUT_TICKS = 600;
    /** Same threshold Promaid uses for "she has not moved for 40 ticks": stuck, not slowly progressing. */
    private static final int STALL_TICKS = 40;

    private final MinecraftServer server;
    private final BodyRegistry bodies;

    public AgentMotionSource(MinecraftServer server, BodyRegistry bodies) {
        this.server = server;
        this.bodies = bodies;
    }

    @Override
    public CompletableFuture<MoveResult> move(ActorRef actor, ActorPosition target, MoveOptions options) {
        if (options.mode() != MoveMode.WALK) {
            return CompletableFuture.supplyAsync(() -> moveNow(actor, target, options), server);
        }
        return TickAction.start(server, "walk", result -> startWalk(actor, target, options, result));
    }

    @Override
    public CompletableFuture<ActionResult> look(ActorRef actor, ActorPosition target) {
        return CompletableFuture.supplyAsync(() -> lookNow(actor, target), server);
    }

    private MoveResult moveNow(ActorRef actor, ActorPosition target, MoveOptions options) {
        BodyRegistry.BodyState body = bodies.state(actor.id()).orElse(null);
        if (body == null) {
            return new MoveResult(ActionOutcome.REJECTED, current(actor), "the agent body is not present");
        }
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

    /** Starts vanilla navigation and completes the move when the body arrives, runs out of path or times out. */
    private void startWalk(ActorRef actor, ActorPosition target, MoveOptions options,
                           TickAction<MoveResult> result) {
        BodyRegistry.BodyState body = bodies.state(actor.id()).orElse(null);
        if (body == null) {
            result.complete(new MoveResult(ActionOutcome.REJECTED, current(actor), "the agent body is not present"));
            return;
        }
        ActorPosition here = positionOf(body);
        if (!here.dimension().equals(target.dimension())) {
            result.complete(new MoveResult(ActionOutcome.REJECTED, here, "this body cannot change dimension"));
            return;
        }
        if (!(body.entity() instanceof PathfinderMob walker)) {
            result.complete(new MoveResult(ActionOutcome.REJECTED, here,
                    "this body cannot walk; it only teleports"));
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
            result.complete(new MoveResult(ActionOutcome.DONE, here, "walked"));
            return;
        }
        PathNavigation navigation = walker.getNavigation();
        result.onClose(navigation::stop);
        // Vanilla's coordinate overload accepts a path ending one block short, including the starting block.
        var destination = net.minecraft.core.BlockPos.containing(target.x(), target.y(), target.z());
        var path = navigation.createPath(destination, 0);
        if (path == null || !navigation.moveTo(path, 1.0D)) {
            result.complete(new MoveResult(ActionOutcome.REJECTED, here, "no path to the target"));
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
                if (BodyOperations.cancelled(actor.id())) {
                    throw new ToolException(ToolError.CANCELLED, "the call was cancelled");
                }
                if (walker.isRemoved()) {
                    finish(ActionOutcome.REJECTED, "the body disappeared");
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
                    finish(ActionOutcome.REJECTED, "the walk timed out");
                    return;
                }
                result.next(ticks, this);
            }

            private void finish(ActionOutcome outcome, String detail) {
                // Report where the walk judged itself to be, not where the registry last saw it: the registered state
                // refreshes on its own schedule, so a caller comparing the answer with the arrival radius would
                // otherwise be told about a position the walk never stood at.
                result.complete(new MoveResult(outcome,
                        new ActorPosition(body.level().dimension().location().toString(),
                                walker.getX(), walker.getY(), walker.getZ()),
                        detail));
            }
        };
        result.next(ticks, step);
    }

    private ActionResult lookNow(ActorRef actor, ActorPosition target) {
        BodyRegistry.BodyState body = bodies.state(actor.id()).orElse(null);
        if (body == null) {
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
        return new ActorPosition(body.level().dimension().location().toString(), at.x, at.y, at.z);
    }
}
