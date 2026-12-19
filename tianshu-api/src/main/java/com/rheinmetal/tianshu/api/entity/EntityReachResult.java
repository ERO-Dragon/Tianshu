package com.rheinmetal.tianshu.api.entity;

import java.util.Objects;

/** Current-action preflight result. A passing result is not a reservation and the action must still revalidate. */
public record EntityReachResult(Code code, String detail, String dimension, Double distance, double maximumDistance,
                                long checkedAtMillis) {

    public enum Code {
        PREFLIGHT_PASSED,
        BODY_UNAVAILABLE,
        WRONG_DIMENSION,
        OUTSIDE_WORLD,
        TARGET_UNLOADED,
        TARGET_MISSING,
        INVALID_TARGET,
        OUT_OF_REACH,
        ACTION_UNAVAILABLE,
        ITEM_MISSING,
        INVALID_ITEM,
        ACTION_NOT_POSSIBLE
    }

    public EntityReachResult {
        Objects.requireNonNull(code, "code");
        detail = detail == null ? "" : detail;
        dimension = dimension == null ? "" : dimension;
        if (distance != null && (!Double.isFinite(distance) || distance < 0.0D)) {
            throw new IllegalArgumentException("distance must be a finite non-negative value");
        }
        if (!Double.isFinite(maximumDistance) || maximumDistance < 0.0D) {
            throw new IllegalArgumentException("maximumDistance must be a finite non-negative value");
        }
        if (checkedAtMillis < 0L) {
            throw new IllegalArgumentException("checkedAtMillis must not be negative");
        }
    }

    public boolean preflightPassed() {
        return code == Code.PREFLIGHT_PASSED;
    }
}
