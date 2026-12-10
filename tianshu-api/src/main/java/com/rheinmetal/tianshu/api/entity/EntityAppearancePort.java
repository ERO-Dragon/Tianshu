package com.rheinmetal.tianshu.api.entity;

import java.util.Optional;

/**
 * Changing how a body looks, without saying how it is drawn.
 *
 * <p>This port is the whole of the appearance contract: bind an id, clear it, read it back. The adapter carries the id
 * to observers and a content mod turns it into pixels, so nothing here mentions models, textures or renderers.</p>
 *
 * <p>Binding survives a world reload with the body, because a companion that comes back with a different face is the
 * same defect as one that comes back with a different inventory.</p>
 */
public interface EntityAppearancePort {

    /** Binds this body to {@code appearance}; binding twice replaces the previous id. */
    void bind(ActorRef actor, AppearanceId appearance);

    /** Returns the body to its default look. */
    void clear(ActorRef actor);

    /** The id this body is bound to, or empty when it has no appearance. */
    Optional<AppearanceId> current(ActorRef actor);
}