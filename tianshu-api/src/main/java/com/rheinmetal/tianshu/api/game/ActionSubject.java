package com.rheinmetal.tianshu.api.game;

/**
 * Whose state an {@link ActionReport} describes.
 *
 * <p>A report has one subject so its fields cannot be read as belonging to two things at once: {@code server.give} moves
 * items into a player's inventory, {@code entity.pickup} into the body's, and both report under {@code gained}. Without
 * this, "the inventory gained one log" would be ambiguous exactly when it matters.</p>
 */
public enum ActionSubject {

    /** The body that performed the action. */
    BODY,

    /** A player the action was aimed at, such as a command's target. */
    PLAYER,

    /** A block at fixed coordinates. */
    BLOCK,

    /** Another entity, identified by its id. */
    ENTITY,

    /** The world as a whole, where no single object was the subject: time, weather, rules, difficulty. */
    WORLD
}
