package com.rheinmetal.tianshu.presence.hud;

/** Selectable visual family for non-loading Presence states. */
public enum PresenceHudVisualPreset {
    PRESET_THREE,
    PRESET_FOUR,
    PRESET_FIVE;

    private final PresenceHudProgram program = PresenceHudProgram.valueOf(name());

    public PresenceHudProgram program() {
        return program;
    }
}
