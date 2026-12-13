package com.rheinmetal.tianshu.presence.hud;

import com.rheinmetal.tianshu.presence.model.PresencePrimaryState;

public enum PresenceHudVisualState {
    IDLE, LISTENING, THINKING, RESPONDING, ERROR, RECONNECTING, LOADING;

    /**
     * Whether the partner badge may be drawn over the icon.
     *
     * <p>Only loading hides it: while a model is still coming up there is nothing to mark yet. An error or
     * a reconnect is the lane talking about itself, not about the partner, so the marker stays visible. It
     * used to disappear exactly when the cloud lane was unconfigured, which read as "the partner is gone"
     * even though the pre-selected partner had not changed.</p>
     */
    public boolean showsPartner() {
        return switch (this) {
            case IDLE, LISTENING, THINKING, RESPONDING, ERROR, RECONNECTING -> true;
            case LOADING -> false;
        };
    }

    public static PresenceHudVisualState from(PresencePrimaryState state) {
        return state == null ? IDLE : valueOf(state.name());
    }
}
