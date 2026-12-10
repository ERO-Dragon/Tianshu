package com.rheinmetal.tianshu.api.entity;

import java.util.concurrent.CompletableFuture;

/**
 * Moving and turning an agent body.
 *
 * <p>Movement modes are a preference, not a promise: a carrier that only teleports refuses {@code WALK}. The port
 * says nothing about legs, gravity or path-finding, because a body may float.</p>
 */
public interface EntityMotionPort {

    CompletableFuture<MoveResult> move(ActorRef actor, ActorPosition target, MoveOptions options);

    CompletableFuture<ActionResult> look(ActorRef actor, ActorPosition target);

    /**
     * Planning and execution of an explicit route; present only on bodies that are steered rather than navigated.
     *
     * <p>A mob carrier plans inside its own navigation, so it has none: its {@code move} already covers this.
     * A human body has no navigation of its own and gets one here.</p>
     */
    default java.util.Optional<BodyRoutePort> route() {
        return java.util.Optional.empty();
    }
}