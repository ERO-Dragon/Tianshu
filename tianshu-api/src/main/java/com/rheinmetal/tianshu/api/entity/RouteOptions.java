package com.rheinmetal.tianshu.api.entity;

/**
 * How a body should walk a route.
 *
 * <p>{@code tolerance} is how close counts as "arrived": a body stops within that distance of the last node rather than
 * demanding it stand on an exact coordinate. {@code jump} lets it hop up a one-block step; a body that must not jump
 * (a fragile prop, a body with passengers) turns it off and gets a failed route instead of a damaged one.</p>
 *
 * <p>{@code doors} lets the plan step through a closed wooden door or fence gate, which needs the body to use it;
 * {@code smoothing} lets the plan come back as straight lines at any heading instead of one step per block.</p>
 */
public record RouteOptions(boolean jump, double tolerance, boolean doors, boolean smoothing) {

    public static final RouteOptions DEFAULT = new RouteOptions(true, 0.8D);

    /** The two-switch form: jump and tolerance only, with doors and smoothing on. */
    public RouteOptions(boolean jump, double tolerance) {
        this(jump, tolerance, true, true);
    }

    public RouteOptions {
        if (!Double.isFinite(tolerance) || tolerance <= 0.0D) {
            throw new IllegalArgumentException("tolerance must be positive: " + tolerance);
        }
    }
}