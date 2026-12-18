package com.rheinmetal.tianshu.echo.model;

import com.rheinmetal.tianshu.echo.runtime.ZonosVoiceMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class Zonos3VoiceSettingsTest {
    @TempDir
    Path directory;

    @Test
    void legacySampleRemainsAnAudioOnlyVoice() {
        TtsModelInfo model = new TtsModelInfo();
        model.defaultVoiceId = "Imogen";
        TtsModelSettings settings = new TtsModelSettings();
        settings.selectedVoiceSample = "reference.wav";

        Zonos3VoiceSettings voice = Zonos3VoiceSettings.from(model, settings);
        var profile = voice.profile(directory, 1.2f, 0);

        assertEquals(ZonosVoiceMode.AUDIO_ONLY, profile.mode());
        assertEquals(directory.resolve("reference.wav"), voice.samplePath(directory));
        assertEquals(directory.resolve("reference.wav").toString(), profile.voiceSample());
        assertTrue(profile.controls().isEmpty());
    }

    @Test
    void explicitModesAndControlsSurviveModelSettingsPersistence() {
        TtsModelSettings settings = new TtsModelSettings();
        settings.zonos3 = new Zonos3VoiceSettings(ZonosVoiceMode.AUDIO_TEXT,
                Zonos3VoiceSettings.BaseSource.BUILT_IN, "Imogen", "", "reference.wav",
                "calm_narration", Map.of("calm", 4.0f, "pitch", 1.0f));

        TtsModelSettings.save(directory, settings);
        TtsModelSettings loaded = TtsModelSettings.load(directory);
        var profile = loaded.zonos3.profile(directory, 1.0f, 0);

        assertEquals(ZonosVoiceMode.AUDIO_TEXT, profile.mode());
        assertEquals("reference.wav", loaded.zonos3.activeSample());
        assertEquals(settings.zonos3.controls(), profile.controls());
    }

    @Test
    void sampleNamesCannotEscapeTheVoiceLibrary() {
        Zonos3VoiceSettings voice = new Zonos3VoiceSettings(ZonosVoiceMode.AUDIO_ONLY,
                Zonos3VoiceSettings.BaseSource.BUILT_IN, "", "", "../outside.wav", "", Map.of());

        assertNull(voice.samplePath(directory));
        assertNull(voice.samplePath(null));
    }

    @Test
    void textOnlyBuiltInUsesTheModelDefaultVoice() {
        TtsModelInfo model = new TtsModelInfo();
        model.defaultVoiceId = "Imogen";

        Zonos3VoiceSettings voice = Zonos3VoiceSettings.from(model, new TtsModelSettings());
        var profile = voice.profile(directory, 1.0f, 0);

        assertEquals(ZonosVoiceMode.TEXT_ONLY, profile.mode());
        assertEquals("Imogen", profile.voiceId());
        assertTrue(profile.controls().isEmpty());
    }
}
