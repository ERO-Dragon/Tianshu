package com.rheinmetal.tianshu.api.entity;

import java.util.Objects;

/** One entity seen by a scan, ordered by distance from the scan origin. */
public record EntityHit(String entityId, String type, String dimension, double x, double y, double z,
                        double distance) {

    /** Keeps callers using the original hit shape working. */
    public EntityHit(String entityId, String type, String dimension, double x, double y, double z) {
        this(entityId, type, dimension, x, y, z, 0.0D);
    }

    public EntityHit {
        Objects.requireNonNull(entityId, "entityId");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(dimension, "dimension");
        if (!Double.isFinite(distance) || distance < 0.0D) {
            throw new IllegalArgumentException("distance must be finite and non-negative");
        }
    }
}
