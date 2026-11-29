package com.rheinmetal.tianshu.presence.hud;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

final class PresenceHudVisualPresetTest {
    @Test
    void exposesThreeSelectedPresets() {
        assertEquals(3, PresenceHudVisualPreset.values().length);
        assertNotNull(PresenceHudVisualPreset.PRESET_THREE);
        assertNotNull(PresenceHudVisualPreset.PRESET_FIVE);
    }

    @Test
    void defaultHudSettingsUsePresetFour() {
        assertEquals(PresenceHudVisualPreset.PRESET_FOUR, PresenceHudSettings.ENABLED.visualPreset());
    }
}
