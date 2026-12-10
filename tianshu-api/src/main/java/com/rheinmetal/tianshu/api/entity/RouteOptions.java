package com.rheinmetal.tianshu.api.entity;

/**
 * How a body should walk a route.
 *
 * <p>{@code tolerance} is how close counts as "arrived": a body stops within that distance of the last node rather than
 * demanding it stand on an exact coordinate. {@code jump} lets it hop up a one-block step; a body that must not jump
 * (a fragile prop, a body with passengers) turns it off and gets a failed route instead of a damaged one.</p>
 */
public record RouteOptions(boolean jump, double tolerance) {

    public static final RouteOptions DEFAULT = new RouteOptions(true, 0.8D);

    public RouteOptions {
        if (!Double.isFinite(tolerance) || tolerance <= 0.0D) {
            throw new IllegalArgumentException("tolerance must be positive: " + tolerance);
        }
    }
}