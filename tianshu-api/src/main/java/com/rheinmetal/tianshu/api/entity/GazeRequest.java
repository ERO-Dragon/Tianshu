package com.rheinmetal.tianshu.api.entity;

/** Maximum distance for a read-only ray from an actor's eyes along its current view direction. */
public record GazeRequest(double maxDistance) {

    public static final double DEFAULT_MAX_DISTANCE = 16.0D;
    public static final double MAX_DISTANCE = 32.0D;

    public GazeRequest {
        if (!Double.isFinite(maxDistance) || maxDistance <= 0.0D) {
            throw new IllegalArgumentException("maxDistance must be finite and positive");
        }
    }
}
