package com.rheinmetal.tianshu.api.entity;

/** A gaze query either identifies the first visible target or explicitly reports that the ray missed. */
public record GazeResult(boolean hit, GazeHit target, long capturedAtMillis) {

    /** Keeps callers using the original result shape working. A timestamp of zero means it was not supplied. */
    public GazeResult(boolean hit, GazeHit target) {
        this(hit, target, 0L);
    }

    public GazeResult {
        if (hit != (target != null)) {
            throw new IllegalArgumentException("hit must match whether a target is present");
        }
        capturedAtMillis = Math.max(0L, capturedAtMillis);
    }

    public static GazeResult miss() {
        return miss(0L);
    }

    public static GazeResult miss(long capturedAtMillis) {
        return new GazeResult(false, null, capturedAtMillis);
    }

    public static GazeResult hit(GazeHit target) {
        return hit(target, 0L);
    }

    public static GazeResult hit(GazeHit target, long capturedAtMillis) {
        return new GazeResult(true, target, capturedAtMillis);
    }
}
