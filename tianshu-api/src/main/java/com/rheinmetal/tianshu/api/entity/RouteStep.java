package com.rheinmetal.tianshu.api.entity;

/**
 * What a body has to do to reach one waypoint.
 *
 * <p>Plain coordinates say where to go; this says how. A consumer that rewrites a route, or drives a body itself, needs
 * the second half: pressing forward walks into a wall, and a one-block rise is only climbed by jumping. The plan carries
 * the intent so every consumer does not have to rediscover it from the terrain.</p>
 */
public enum RouteStep {

    /** Walk along the ground to the node. */
    WALK,

    /** The node is one block higher: jump while moving, or the body stops against the step. */
    JUMP,

    /** The node is lower: keep going and let the drop happen. */
    DROP,

    /** Swim to the node: the way there is water, so forward alone would sink. */
    SWIM,

    /**
     * A closed door or fence gate is in the way: use it first, then walk through.
     *
     * <p>This step needs the body to have hands — {@link EntityCapability#USE}. A planner told the body cannot open
     * doors avoids them instead of planning a step the body would stall on.</p>
     */
    OPEN
}