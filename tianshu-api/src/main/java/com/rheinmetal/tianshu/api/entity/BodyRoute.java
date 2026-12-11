package com.rheinmetal.tianshu.api.entity;

import java.util.List;
import java.util.Objects;

/**
 * A concrete path a body can walk, as plain data.
 *
 * <p>Data rather than an opaque handle on purpose: a consumer may read where the body is going, cut a path short, splice
 * two plans together, or build one itself without ever asking the platform to plan. The platform executes whatever it is
 * handed, and says so when it cannot.</p>
 *
 * <p>Nodes are absolute world coordinates in one dimension, ordered from the first step to the destination. The first
 * node is not required to be where the body is for a caller-built route; execution starts at the nearest sensible
 * node.</p>
 */
public record BodyRoute(String dimension, List<RouteNode> nodes) {

    public BodyRoute {
        Objects.requireNonNull(dimension, "dimension");
        if (dimension.isBlank()) {
            throw new IllegalArgumentException("dimension must not be blank");
        }
        nodes = List.copyOf(Objects.requireNonNull(nodes, "nodes"));
    }

    /**
     * One waypoint: where the feet go, not the eyes, and how to get there.
     *
     * <p>{@code step} is how the body reaches this node from the previous one, which is what makes a route usable by a
     * consumer that drives the body itself. It defaults to {@code WALK}, so a caller holding only coordinates still
     * builds a valid route.</p>
     */
    public record RouteNode(double x, double y, double z, RouteStep step) {

        public RouteNode {
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
                throw new IllegalArgumentException("route node must be finite: " + x + "," + y + "," + z);
            }
            step = step == null ? RouteStep.WALK : step;
        }

        /** A node reached by walking; the shape most callers build by hand. */
        public RouteNode(double x, double y, double z) {
            this(x, y, z, RouteStep.WALK);
        }

        /** Distance from a position to this node, ignoring which dimension it is in. */
        public double distanceTo(double fromX, double fromY, double fromZ) {
            double dx = x - fromX;
            double dy = y - fromY;
            double dz = z - fromZ;
            return Math.sqrt(dx * dx + dy * dy + dz * dz);
        }
    }
}