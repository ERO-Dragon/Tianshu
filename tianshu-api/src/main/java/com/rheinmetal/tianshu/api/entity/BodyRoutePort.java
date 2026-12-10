package com.rheinmetal.tianshu.api.entity;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * Route planning and execution for a body that has to be steered rather than navigated.
 *
 * <p>A mob carrier plans for itself; a human body has no {@code PathNavigation}, so the platform walks it along a route
 * it was given. Both directions are public: a consumer can ask for a plan and then edit it, or hand over a route it
 * built itself — the executor takes data, not a plan handle.</p>
 *
 * <p>A route runs on the server tick. {@link #follow} returns when the route has been accepted, not when the body has
 * finished walking it; {@link #current} is how progress is read, and {@link #cancel} is how it stops early.</p>
 */
public interface BodyRoutePort {

    /**
     * Plans a route to a destination.
     *
     * @return a finished route, or a future that fails when there is no way there in this dimension
     */
    CompletableFuture<BodyRoute> plan(ActorRef actor, ActorPosition target, RouteOptions options);

    /** Starts walking a route; replacing a running one is allowed and cancels the old. */
    CompletableFuture<Void> follow(ActorRef actor, BodyRoute route, RouteOptions options);

    /** What the body is walking right now, with how far along it is. Empty when it is not walking a route. */
    Optional<Progress> current(ActorRef actor);

    /**
     * Stops walking and releases the input the route was holding.
     *
     * @return false when there was nothing to cancel
     */
    boolean cancel(ActorRef actor);

    /** Where a route has got to. */
    record Progress(BodyRoute route, int node, Status status) {

        public Progress {
            if (node < 0) {
                throw new IllegalArgumentException("node index must not be negative: " + node);
            }
        }
    }

    /** How a route ended, or that it has not. */
    enum Status {
        FOLLOWING, ARRIVED, FAILED, CANCELLED
    }
}