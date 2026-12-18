package com.rheinmetal.tianshu.api.entity;

import com.rheinmetal.tianshu.api.game.InventorySnapshot;
import com.rheinmetal.tianshu.api.tool.ToolError;
import com.rheinmetal.tianshu.api.tool.ToolException;

import java.util.concurrent.CompletableFuture;

/**
 * What an actor can perceive without changing the world: nearby blocks and entities, its view ray, and its inventory.
 *
 * <p>Read-only and side-less: it never changes the world, so it needs no capability and no switch. An adapter
 * clamps the query radius, result count, and candidate collection; a body that does not exist is {@code UNAVAILABLE},
 * not an empty result.</p>
 */
public interface EntityQueryPort {

    CompletableFuture<ScanResult> scan(ActorRef actor, ScanRequest request);

    /**
     * Reports the first block or pickable entity along the actor's current view direction.
     * Older and third-party providers remain source-compatible and report the missing capability explicitly.
     */
    default CompletableFuture<GazeResult> gaze(ActorRef actor, GazeRequest request) {
        return CompletableFuture.failedFuture(new ToolException(ToolError.UNAVAILABLE,
                "the carrier does not provide gaze sensing"));
    }

    CompletableFuture<InventorySnapshot> inventory(ActorRef actor);
}
