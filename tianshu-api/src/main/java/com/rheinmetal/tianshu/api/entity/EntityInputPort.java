package com.rheinmetal.tianshu.api.entity;

import java.util.Optional;

/**
 * Driving a body by input instead of by destination.
 *
 * <p>A player-typed body has no vanilla navigation: there is no path-finder to hand a target to, so the driving mod
 * plans the route itself and leaves the body's feet to us. This port is how it does that — hold, replace, release —
 * and it is why such a body does not declare {@link EntityCapability#MOVE} and answers
 * {@code UNSUPPORTED_ACTOR} from {@code entity.move} instead of pretending to walk somewhere on its own.</p>
 *
 * <p>Ownership is checked before the call, so the port carries no lease of its own: only the module that owns the
 * body reaches it, and a second {@code drive} from that same owner replaces the first. Releasing is the platform's
 * job on cancel, disconnect and unload — a body must never be left holding a key nobody is pressing.</p>
 */
public interface EntityInputPort {

    /** Holds this input from now on; replaces whatever was held. */
    void drive(ActorRef actor, BodyInput input);

    /** Releases everything; the body stops under its own physics. */
    void release(ActorRef actor);

    /** What is held right now, for diagnostics and for a driver reattaching to a body it lost track of. */
    Optional<BodyInput> current(ActorRef actor);
}