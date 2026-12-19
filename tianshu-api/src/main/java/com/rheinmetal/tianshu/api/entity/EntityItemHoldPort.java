package com.rheinmetal.tianshu.api.entity;

import java.util.concurrent.CompletableFuture;

/** A persistent use belongs to the carrier. Ending an old session must never affect a newer one. */
public interface EntityItemHoldPort {
    CompletableFuture<ItemHoldState> current(ActorRef actor);

    CompletableFuture<ItemHoldState> start(ActorRef actor);

    /** Release triggers the item's normal release effect. Cancellation drops the hold without triggering it. */
    CompletableFuture<ItemHoldState> end(ActorRef actor, String sessionId, boolean release);
}
