package com.rheinmetal.tianshu.echo.runtime;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Checks what a voice profile says about the two conditioning sources a voice can have.
 *
 * <p>The mode is inferred when the caller does not name one, and the inference is what keeps a request from silently
 * losing half of its voice: a stored clip must not swallow the panel's sliders, an empty slider set must not turn a
 * cloned voice into an unconditioned one, and a voice entry that names its clip by path must not be mistaken for one
 * that has no clip at all.</p>
 */
class TtsVoiceProfileControlsTest {
    @Test
    void aProfileWithoutAClipSpeaksFromControls() {
        assertEquals(ZonosVoiceMode.TEXT_ONLY, TtsVoiceProfile.defaults().mode());
        assertEquals(ZonosVoiceMode.TEXT_ONLY, new TtsVoiceProfile("", 1f, 0, "").mode());
    }

    @Test
    void aClipWithoutControlsClonesTheClip() {
        TtsVoiceProfile profile = new TtsVoiceProfile("voice", 1f, 0, "", new float[]{0.1f, 0.2f}, 24_000, "");
        assertEquals(ZonosVoiceMode.AUDIO_ONLY, profile.mode());
        assertTrue(profile.controls().isEmpty(), "no controls were given");
    }

    @Test
    void aClipAndControlsUseBoth() {
        TtsVoiceProfile profile = new TtsVoiceProfile("voice", 1f, 0, "", new float[]{0.1f},
                24_000, "", Map.of("pace", 1.0f), null);
        assertEquals(ZonosVoiceMode.AUDIO_TEXT, profile.mode());
        assertEquals(1.0f, profile.controls().get("pace"));
    }

    @Test
    void aClipNamedOnlyByPathStillCountsAsAClip() {
        // A stored voice entry carries the file path, not the samples: reading only the samples turned it into a
        // control-only request and the clone was silently skipped.
        TtsVoiceProfile named = new TtsVoiceProfile("voice", 1f, 0, "voices/me.wav");
        assertEquals(ZonosVoiceMode.AUDIO_ONLY, named.mode());
        assertTrue(named.hasReferenceClip(), "a path is a clip");

        TtsVoiceProfile steered = new TtsVoiceProfile("voice", 1f, 0, "voices/me.wav",
                new float[0], 1, "", Map.of("pace", 1.0f), null);
        assertEquals(ZonosVoiceMode.AUDIO_TEXT, steered.mode());
    }

    @Test
    void controlsThatAskForNothingDoNotClaimToSteerTheVoice() {
        Map<String, Float> silent = new HashMap<>();
        silent.put("pace", 0.0f);
        TtsVoiceProfile profile = new TtsVoiceProfile("voice", 1f, 0, "", new float[]{0.1f}, 24_000, "",
                silent, null);
        assertEquals(ZonosVoiceMode.AUDIO_ONLY, profile.mode());
    }

    @Test
    void anExplicitModeIsKept() {
        // Asking for the clip alone has to survive a leftover slider value in the stored profile.
        TtsVoiceProfile profile = new TtsVoiceProfile("voice", 1f, 0, "", new float[]{0.1f}, 24_000, "",
                Map.of("pace", 2.0f), ZonosVoiceMode.AUDIO_ONLY);
        assertEquals(ZonosVoiceMode.AUDIO_ONLY, profile.mode());
        assertEquals(2.0f, profile.controls().get("pace"), "the value is kept; the mode decides whether it is used");
    }

    @Test
    void theModesSayWhichSourceEachOneNeeds() {
        assertTrue(ZonosVoiceMode.AUDIO_ONLY.requiresReference(), "the clip is the voice");
        assertTrue(ZonosVoiceMode.AUDIO_TEXT.requiresReference(), "the clip is the identity");
        assertFalse(ZonosVoiceMode.TEXT_ONLY.requiresReference(), "controls can stand alone");

        assertFalse(ZonosVoiceMode.AUDIO_ONLY.usesControls(), "the clip-only mode ignores every control");
        assertTrue(ZonosVoiceMode.AUDIO_TEXT.usesControls());
        assertTrue(ZonosVoiceMode.TEXT_ONLY.usesControls());
    }

    @Test
    void theControlMapCannotBeEditedThroughTheProfile() {
        Map<String, Float> mutable = new HashMap<>();
        mutable.put("pace", 1.0f);
        TtsVoiceProfile profile = new TtsVoiceProfile("", 1f, 0, "", new float[0], 1, "", mutable, null);
        mutable.put("pace", 3.0f);
        assertEquals(1.0f, profile.controls().get("pace"), "the profile copied the map it was given");
        assertThrows(UnsupportedOperationException.class, () -> profile.controls().put("pace", 2.0f));
        assertThrows(UnsupportedOperationException.class, () -> profile.controls().clear());
        assertEquals(1.0f, profile.controls().get("pace"), "clearing the copy did not change the profile");
    }
}
