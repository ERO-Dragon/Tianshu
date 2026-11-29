package com.rheinmetal.tianshu.presence.hud;

/** The six settled distance fields, also sampled when a morph is interrupted. */
public record PresenceShapeWeights(float idle, float listening, float thinking, float responding, float error, float reconnecting) {
    static PresenceShapeWeights forState(PresenceHudVisualState state) {
        return switch (state) {
            case IDLE, LOADING -> new PresenceShapeWeights(1, 0, 0, 0, 0, 0);
            case LISTENING -> new PresenceShapeWeights(0, 1, 0, 0, 0, 0);
            case THINKING -> new PresenceShapeWeights(0, 0, 1, 0, 0, 0);
            case RESPONDING -> new PresenceShapeWeights(0, 0, 0, 1, 0, 0);
            case ERROR -> new PresenceShapeWeights(0, 0, 0, 0, 1, 0);
            case RECONNECTING -> new PresenceShapeWeights(0, 0, 0, 0, 0, 1);
        };
    }

    PresenceShapeWeights towards(PresenceShapeWeights to, float t) {
        if (equals(to)) return this;
        return new PresenceShapeWeights(
                idle + (to.idle - idle) * t,
                listening + (to.listening - listening) * t,
                thinking + (to.thinking - thinking) * t,
                responding + (to.responding - responding) * t,
                error + (to.error - error) * t,
                reconnecting + (to.reconnecting - reconnecting) * t);
    }
}
