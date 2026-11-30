package com.rheinmetal.tianshu.presence.hud;

public interface PresenceHudSettings {
    double MIN_ICON_SIZE_PIXELS = 16.0D;
    double DEFAULT_ICON_SIZE_PIXELS = 28.0D;
    double MAX_ICON_SIZE_PIXELS = 96.0D;

    PresenceHudSettings ENABLED = new PresenceHudSettings() {
    };

    default boolean hudEnabled() {
        return true;
    }

    default boolean repliesEnabled() {
        return true;
    }

    default double replyOption(ReplyOption option) {
        return option.initial;
    }

    default long replyHoldMillis() {
        return Math.round(replyOption(ReplyOption.HOLD) * 1000);
    }

    default boolean iconEnabled() {
        return true;
    }

    default double iconSizePixels() {
        return DEFAULT_ICON_SIZE_PIXELS;
    }

    default PresenceHudVisualPreset visualPreset() {
        return PresenceHudVisualPreset.PRESET_FOUR;
    }

    /**
     * Horizontal icon center as a normalized screen coordinate.
     */
    default double iconPositionX() {
        return 0.5D;
    }

    /**
     * Vertical icon center as a normalized screen coordinate. A negative value keeps the default
     * experience-bar anchor, allowing the anchor to follow GUI scaling and icon size changes.
     */
    default double iconPositionY() {
        return -1.0D;
    }
}
