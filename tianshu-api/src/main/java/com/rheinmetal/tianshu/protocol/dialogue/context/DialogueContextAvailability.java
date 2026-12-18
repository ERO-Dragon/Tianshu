package com.rheinmetal.tianshu.protocol.dialogue.context;

/** Describes whether a context frame contains a successful world capture. */
public enum DialogueContextAvailability {
    /** No capture has been associated with this turn. */
    UNKNOWN,
    /** The world context was captured successfully. NONE target means a successful capture with no hit. */
    AVAILABLE,
    /** The player has no active world. */
    WORLD_UNAVAILABLE,
    /** A world capture was attempted but failed. */
    CAPTURE_FAILED;

    public boolean contextAvailable() {
        return this == AVAILABLE;
    }

    public boolean worldAvailable() {
        return this == AVAILABLE || this == CAPTURE_FAILED;
    }
}
