package com.rheinmetal.tianshu.echo.runtime;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;

class TtsVoiceProfileTest {
    @Test
    void requestControlOverridesMergeWithoutMutatingTheBaseProfile() {
        TtsVoiceProfile base = new TtsVoiceProfile("Meilin", 1.0F, 0, "", null, 1, "",
                Map.of("age", 1.5F, "happy", 2.0F), ZonosVoiceMode.TEXT_ONLY);

        TtsVoiceProfile request = base.withControlOverrides(Map.of("happy", 0.0F, "pace", 1.25F));

        assertNotSame(base, request);
        assertEquals(Map.of("age", 1.5F, "pace", 1.25F), request.controls());
        assertEquals(Map.of("age", 1.5F, "happy", 2.0F), base.controls());
        assertEquals("Meilin", request.voiceId());
    }

    @Test
    void emptyRequestOverridesPreserveTheBaseProfile() {
        TtsVoiceProfile base = new TtsVoiceProfile("Meilin", 1.0F, 0, "");

        assertEquals(base, base.withControlOverrides(Map.of()));
    }

    @Test
    void requestControlsEnableSteeringAlongsideAReferenceClip() {
        TtsVoiceProfile base = new TtsVoiceProfile("", 1.0F, 0, "reference.wav",
                null, 24_000, "", Map.of(), ZonosVoiceMode.AUDIO_ONLY);

        TtsVoiceProfile request = base.withControlOverrides(Map.of("happy", 1.0F));

        assertEquals(ZonosVoiceMode.AUDIO_TEXT, request.mode());
        assertEquals(ZonosVoiceMode.AUDIO_ONLY, base.mode());
        assertEquals("reference.wav", request.voiceSample());
    }
}
