package com.rheinmetal.tianshu.api.entity;

import com.rheinmetal.tianshu.api.tool.CancellationSignal;
import com.rheinmetal.tianshu.api.tool.ToolError;
import com.rheinmetal.tianshu.api.tool.ToolException;

import java.util.concurrent.CompletableFuture;

/**
 * Server-side allocation of an NPC at a world position on behalf of a module.
 *
 * <p>Allocation is a pair: a module that brings a body into the world has to be able to take it out again, or the only
 * way to remove one is an operator command and every module-spawned NPC outlives the module that wanted it. Both calls
 * answer to the same owner rule — the module that asked for the body is the only one allowed to act on it.</p>
 */
public interface EntitySpawnPort {
    /**
     * Asks the server to bring one body into the world.
     *
     * <p>{@code marker} and {@code human} are built in. The generic {@code custom} carrier requires a
     * server with registered body types. A module may also request its own declared {@code <module>:<name>}.
     * An unavailable type fails with {@code body.kind.invalid}, a foreign one with {@code body.kind.foreign}.</p>
     *
     * @param moduleId   the requesting module, and the namespace that owns any declared type it names
     * @param position   where to put the body, in the dimension the position names
     */
    CompletableFuture<EntityActor> spawn(String moduleId, String kind, ActorPosition position);

    /** Records both the requesting module and the player on whose behalf it acts. */
    CompletableFuture<EntityActor> spawn(BodyController controller, String kind, ActorPosition position);

    /** Adapters that queue work must also check cancellation on the world thread before creating the body. */
    default CompletableFuture<EntityActor> spawn(BodyController controller, String kind, ActorPosition position,
                                                  CancellationSignal cancellation) {
        if (cancellation.isCancelled()) {
            return CompletableFuture.failedFuture(new ToolException(ToolError.CANCELLED, "the call was cancelled"));
        }
        return spawn(controller, kind, position);
    }

    /**
     * Removes a body this module spawned, and drops its record with it.
     *
     * <p>Release drops no items. An unloaded custom carrier keeps its record and reports
     * {@code body.target.unloaded} so its owner can retry when the chunk loads.</p>
     *
     * @param moduleId the module that spawned it, and the only one allowed to release it
     * @param bodyId   the body to remove
     */
    CompletableFuture<Void> release(String moduleId, String bodyId);

    /** Scoped requests require an adapter that enforces player ownership. */
    CompletableFuture<Void> release(BodyController controller, String bodyId);

    /** Adapters that queue work must also check cancellation on the world thread before removing the body. */
    default CompletableFuture<Void> release(BodyController controller, String bodyId, CancellationSignal cancellation) {
        if (cancellation.isCancelled()) {
            return CompletableFuture.failedFuture(new ToolException(ToolError.CANCELLED, "the call was cancelled"));
        }
        return release(controller, bodyId);
    }

    /**
     * Brings a body that went offline back into the world where it stopped.
     *
     * <p>A human body taken out of the player list without being released — kicked — stays offline across restarts
     * and logins. This is the module saying "come back"; a platform that has no such notion refuses.</p>
     */
    default CompletableFuture<EntityActor> recall(String moduleId, String bodyId) {
        return CompletableFuture.failedFuture(BodyFailure.BODY_REQUIRED.exception());
    }

    /**
     * Releases this module's present bodies when the module leaves a running world.
     * Unloaded carriers retain their records. World shutdown saves bodies instead of withdrawing them.
     */
    void withdrawAll(String moduleId);
}
