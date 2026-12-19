package com.rheinmetal.tianshu.api.entity;

import com.rheinmetal.tianshu.api.game.ActionReport;

import java.util.Objects;

/** One body's current held use, or its most recent terminal receipt until another use starts. */
public record ItemHoldState(Phase phase, String sessionId, String itemId, int elapsedTicks, int limitTicks,
                            ActionReport report) {
    public enum Phase {
        UNSUPPORTED, IDLE, HOLDING, RELEASED, CANCELLED, FINISHED, INTERRUPTED, TIMED_OUT
    }

    public static final ItemHoldState UNSUPPORTED = new ItemHoldState(Phase.UNSUPPORTED, "", "", 0, 0, null);
    public static final ItemHoldState IDLE = new ItemHoldState(Phase.IDLE, "", "", 0, 0, null);

    public ItemHoldState {
        Objects.requireNonNull(phase, "phase");
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(itemId, "itemId");
        if (elapsedTicks < 0 || limitTicks < 0) {
            throw new IllegalArgumentException("duration must be nonnegative");
        }
        if (phase != Phase.UNSUPPORTED && phase != Phase.IDLE && sessionId.isBlank()) {
            throw new IllegalArgumentException("a held use requires a session id");
        }
    }
}
