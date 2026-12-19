package com.rheinmetal.tianshu.api.entity;

import java.util.concurrent.CompletableFuture;

/** A provider's read-only check of whether an action's current preconditions appear to hold. */
public interface EntityReachPort {

    CompletableFuture<EntityReachResult> check(ActorRef actor, EntityReachRequest request);
}
