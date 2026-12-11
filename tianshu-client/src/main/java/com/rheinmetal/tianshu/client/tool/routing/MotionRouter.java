package com.rheinmetal.tianshu.client.tool.routing;

import com.rheinmetal.tianshu.api.entity.ActionResult;
import com.rheinmetal.tianshu.api.entity.ActorPosition;
import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.entity.EntityActors;
import com.rheinmetal.tianshu.api.entity.EntityActions;
import com.rheinmetal.tianshu.api.entity.EntityMotionPort;
import com.rheinmetal.tianshu.api.entity.BodyFailure;
import com.rheinmetal.tianshu.api.entity.EntityActor;
import com.rheinmetal.tianshu.api.entity.MoveMode;
import com.rheinmetal.tianshu.api.entity.MoveOptions;
import com.rheinmetal.tianshu.api.tool.BodyAutonomy;
import com.rheinmetal.tianshu.api.tool.ServerBodyAutonomyCeiling;
import com.rheinmetal.tianshu.api.entity.MoveResult;
import com.rheinmetal.tianshu.api.tool.ToolError;
import com.rheinmetal.tianshu.api.tool.ToolException;

import java.util.concurrent.CompletableFuture;

/**
 * Routes motion calls to whichever provider owns the body.
 *
 * <p>The port registered with the platform is this router, not an implementation: the built-in carriers and a
 * third-party carrier are reached the same way, and "no provider owns this body" is an honest {@code UNAVAILABLE}.</p>
 */
public final class MotionRouter implements EntityMotionPort {

    @Override
    public CompletableFuture<MoveResult> move(ActorRef actor, ActorPosition target, MoveOptions options) {
        var body = EntityActors.resolve(actor.id());
        if (body.isEmpty()) {
            return noHandler();
        }
        MoveOptions allowed;
        try {
            allowed = movementFor(body.get(), options, ServerBodyAutonomyCeiling.current());
        } catch (ToolException denied) {
            return CompletableFuture.failedFuture(denied);
        }
        return EntityActors.actions(actor.id())
                .flatMap(EntityActions::motion)
                .map(handler -> handler.move(actor, target, allowed))
                .orElseGet(MotionRouter::noHandler);
    }

    /**
     * Which movement a survival-tier caller may ask for.
     *
     * <p>Walking is honest whatever finds the way: the body crosses the ground at its own speed and is stopped by the
     * same walls a player is, so a body the platform drives — a player-typed one, which has no navigation of its own —
     * is not asking for anything a native walker is not. Teleporting and flying are the modes that skip the world, and
     * those stay cheat-grade unless the carrier does them natively.</p>
     */
    private static MoveOptions movementFor(EntityActor body, MoveOptions request, ServerBodyAutonomyCeiling switchboard) {
        if (switchboard.permits(BodyAutonomy.CHEAT)) {
            return request;
        }
        var nativeModes = body.nativeMovementModes();
        if (request.mode() == MoveMode.WALK) {
            return request;
        }
        if (request.mode() == MoveMode.ANY) {
            // Prefer the carrier's own way; otherwise walk, which the platform can always drive. Never a mode nobody
            // is allowed to use, and never a silent choice of the one that skips the world.
            for (MoveMode mode : MoveMode.values()) {
                if (mode != MoveMode.ANY && nativeModes.contains(mode)) {
                    return new MoveOptions(mode, request.arriveRadius());
                }
            }
            return new MoveOptions(MoveMode.WALK, request.arriveRadius());
        }
        if (nativeModes.contains(request.mode())) {
            return request;
        }
        throw BodyFailure.AUTONOMY_DENIED.exception();
    }

    @Override
    public CompletableFuture<ActionResult> look(ActorRef actor, ActorPosition target) {
        return EntityActors.actions(actor.id())
                .flatMap(EntityActions::motion)
                .map(handler -> handler.look(actor, target))
                .orElseGet(MotionRouter::noHandler);
    }

    private static <T> CompletableFuture<T> noHandler() {
        return CompletableFuture.failedFuture(new ToolException(ToolError.UNAVAILABLE,
                "no motion handler for this actor"));
    }
}