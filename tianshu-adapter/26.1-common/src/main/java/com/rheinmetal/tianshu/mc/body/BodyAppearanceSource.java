package com.rheinmetal.tianshu.mc.body;

import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.entity.AppearanceId;
import com.rheinmetal.tianshu.api.entity.BodyFailure;
import com.rheinmetal.tianshu.api.entity.EntityAppearancePort;

import java.util.Optional;

/**
 * Binds an appearance id to a built-in carrier.
 *
 * <p>The registry stores the id with the body, so it survives a reload with the body it belongs to; this class is only
 * the boundary between the port and that record.</p>
 */
public final class BodyAppearanceSource implements EntityAppearancePort {

    private final BodyRegistry bodies;

    public BodyAppearanceSource(BodyRegistry bodies) {
        this.bodies = bodies;
    }

    @Override
    public void bind(ActorRef actor, AppearanceId appearance) {
        if (!bodies.callOnServer(() -> bodies.bindAppearance(actor.id(), appearance))) {
            throw BodyFailure.BODY_REQUIRED.exception();
        }
    }

    @Override
    public void clear(ActorRef actor) {
        bodies.callOnServer(() -> bodies.clearAppearance(actor.id()));
    }

    @Override
    public Optional<AppearanceId> current(ActorRef actor) {
        return bodies.callOnServer(() -> bodies.appearance(actor.id()));
    }
}