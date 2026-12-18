package com.rheinmetal.tianshu.api.entity;

import java.util.Objects;

/** One non-air block seen by a scan, ordered by distance from the scan origin. */
public record BlockHit(String blockId, String dimension, int x, int y, int z, double distance) {

    /** Keeps callers using the original hit shape working. */
    public BlockHit(String blockId, String dimension, int x, int y, int z) {
        this(blockId, dimension, x, y, z, 0.0D);
    }

    public BlockHit {
        Objects.requireNonNull(blockId, "blockId");
        Objects.requireNonNull(dimension, "dimension");
        if (!Double.isFinite(distance) || distance < 0.0D) {
            throw new IllegalArgumentException("distance must be finite and non-negative");
        }
    }
}
