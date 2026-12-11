package com.rheinmetal.tianshu.api.entity;

import java.util.Optional;

/**
 * Driving a body by input instead of by destination.
 *
 * <p>A player-typed body declares {@link EntityCapability#MOVE} — it can be moved — but no native movement mode:
 * there is no path-finder of its own to hand a target to. This port is the proton layer underneath that: hold, replace,
 * release. {@code entity.move} on such a body plans a route and then presses these keys, and a consumer that wants to
 * compose its own behaviour (sprint while jumping, turn without walking) uses this directly.</p>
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