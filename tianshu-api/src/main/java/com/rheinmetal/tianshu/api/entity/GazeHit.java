package com.rheinmetal.tianshu.api.entity;

import java.util.Objects;

/** A concrete target and hit point returned by a gaze query. */
public record GazeHit(
        GazeTargetKind kind,
        String targetId,
        String targetType,
        ActorPosition position,
        double distance,
        BlockCoordinates blockCoordinates
) {

    /** Exact integer block coordinates, present only when {@link #kind()} is {@link GazeTargetKind#BLOCK}. */
    public record BlockCoordinates(int x, int y, int z) {
    }

    public GazeHit {
        Objects.requireNonNull(kind, "kind");
        targetId = targetId == null ? "" : targetId.trim();
        targetType = targetType == null ? "" : targetType.trim();
        Objects.requireNonNull(position, "position");
        if (!Double.isFinite(distance) || distance < 0.0D) {
            throw new IllegalArgumentException("distance must be finite and non-negative");
        }
        if ((kind == GazeTargetKind.BLOCK) != (blockCoordinates != null)) {
            throw new IllegalArgumentException("block coordinates must be present only for block hits");
        }
    }
}
