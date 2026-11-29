package com.rheinmetal.tianshu.presence.hud;

import com.rheinmetal.tianshu.presence.model.PresencePrimaryState;

public enum PresenceHudVisualState {
    IDLE, LISTENING, THINKING, RESPONDING, ERROR, RECONNECTING, LOADING;

    public boolean showsPartner() {
        return switch (this) {
            case IDLE, LISTENING, THINKING, RESPONDING -> true;
            case LOADING, ERROR, RECONNECTING -> false;
        };
    }

    public static PresenceHudVisualState from(PresencePrimaryState state) {
        return state == null ? IDLE : valueOf(state.name());
    }
}
