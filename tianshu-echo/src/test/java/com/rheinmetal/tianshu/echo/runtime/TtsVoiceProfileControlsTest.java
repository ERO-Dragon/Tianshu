package com.rheinmetal.tianshu.echo.runtime;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Checks what a voice profile says about the two conditioning sources a voice can have.
 *
 * <p>The mode is inferred when the caller does not name one, and the inference is what keeps a request from silently
 * losing half of its voice: a stored clip must not swallow the panel's sliders, and an empty slider set must not turn
 * a cloned voice into an unconditioned one.</p>
 */
class TtsVoiceProfileControlsTest {
    @Test
    void aProfileWithoutAClipSpeaksFromControls() {
        assertEquals(TtsVoiceMode.TEXT, TtsVoiceProfile.defaults().mode());
        assertEquals(TtsVoiceMode.TEXT, new TtsVoiceProfile("", 1f, 0, "").mode());
    }

    @Test
    void aClipWithoutControlsClonesTheClip() {
        TtsVoiceProfile profile = new TtsVoiceProfile("voice", 1f, 0, "", new float[]{0.1f, 0.2f}, 24_000, "");
        assertEquals(TtsVoiceMode.REFERENCE, profile.mode());
        assertTrue(profile.controls().isEmpty(), "no controls were given");
    }

    @Test
    void aClipAndControlsUseBoth() {
        TtsVoiceProfile profile = new TtsVoiceProfile("voice", 1f, 0, "", new float[]{0.1f},
                24_000, "", null, Map.of("pace", 1.0f));
        assertEquals(TtsVoiceMode.REFERENCE_AND_TEXT, profile.mode());
        assertEquals(1.0f, profile.controls().get("pace"));
    }

    @Test
    void controlsThatAskForNothingDoNotClaimToSteerTheVoice() {
        Map<String, Float> silent = new HashMap<>();
        silent.put("pace", 0.0f);
        TtsVoiceProfile profile = new TtsVoiceProfile("voice", 1f, 0, "", new float[]{0.1f}, 24_000, "", null, silent);
        assertEquals(TtsVoiceMode.REFERENCE, profile.mode());
    }

    @Test
    void anExplicitModeIsKept() {
        // Asking for the clip alone has to survive a leftover slider value in the stored profile.
        TtsVoiceProfile profile = new TtsVoiceProfile("voice", 1f, 0, "", new float[]{0.1f}, 24_000, "",
                TtsVoiceMode.REFERENCE, Map.of("pace", 2.0f));
        assertEquals(TtsVoiceMode.REFERENCE, profile.mode());
        assertEquals(2.0f, profile.controls().get("pace"), "the value is kept; the mode decides whether it is used");
    }

    @Test
    void theControlMapCannotBeEditedThroughTheProfile() {
        Map<String, Float> mutable = new HashMap<>();
        mutable.put("pace", 1.0f);
        TtsVoiceProfile profile = new TtsVoiceProfile("", 1f, 0, "", new float[0], 1, "", null, mutable);
        mutable.put("pace", 3.0f);
        assertEquals(1.0f, profile.controls().get("pace"), "the profile copied the map it was given");
        assertThrows(UnsupportedOperationException.class, () -> profile.controls().put("pace", 2.0f));
        assertThrows(UnsupportedOperationException.class, () -> profile.controls().clear());
        assertEquals(1.0f, profile.controls().get("pace"), "clearing the copy did not change the profile");
    }
}
