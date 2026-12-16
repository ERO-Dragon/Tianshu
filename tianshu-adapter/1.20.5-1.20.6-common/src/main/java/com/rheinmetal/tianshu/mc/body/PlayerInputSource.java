package com.rheinmetal.tianshu.mc.body;

import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.entity.BodyFailure;
import com.rheinmetal.tianshu.api.entity.BodyInput;
import com.rheinmetal.tianshu.api.entity.EntityInputPort;

import java.util.Optional;

/**
 * Held input for a player body.
 *
 * <p>The registry owns the state and presses the keys once per tick, because a held key is a property of the body, not
 * of the call that set it: it has to survive the call returning, and it has to be released when the body goes away.
 * This class is only the boundary between the port and that state.</p>
 */
public final class PlayerInputSource implements EntityInputPort {

    private final BodyRegistry bodies;

    public PlayerInputSource(BodyRegistry bodies) {
        this.bodies = bodies;
    }

    @Override
    public void drive(ActorRef actor, BodyInput input) {
        if (!bodies.callOnServer(() -> bodies.driveInput(actor.id(), input))) {
            throw BodyFailure.KIND_INVALID.exception("that body is not player-driven");
        }
    }

    @Override
    public void release(ActorRef actor) {
        bodies.callOnServer(() -> bodies.releaseInput(actor.id()));
    }

    @Override
    public Optional<BodyInput> current(ActorRef actor) {
        return bodies.callOnServer(() -> bodies.heldInput(actor.id()));
    }
}