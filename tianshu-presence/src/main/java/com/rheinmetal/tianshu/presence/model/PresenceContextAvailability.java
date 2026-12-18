package com.rheinmetal.tianshu.presence.model;

/** Describes the availability of the latest interaction-context capture. */
public enum PresenceContextAvailability {
    UNKNOWN,
    AVAILABLE,
    WORLD_UNAVAILABLE,
    CAPTURE_FAILED;

    public boolean worldAvailable(boolean playerKnown) {
        return this == AVAILABLE || (this == CAPTURE_FAILED && playerKnown);
    }
}
