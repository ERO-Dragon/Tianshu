package com.rheinmetal.tianshu.echo.model;

import com.rheinmetal.tianshu.echo.runtime.ZonosVoiceMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class Zonos3VoiceSettingsTest {
    @TempDir
    Path directory;

    @Test
    void aFreshVoiceUsesTheModelsDefaultVoiceWithoutSteering() {
        TtsModelInfo model = new TtsModelInfo();
        model.defaultVoiceId = "Meilin";
        model.bundledVoiceSample = "voice-zh-03.wav";

        Zonos3VoiceSettings voice = Zonos3VoiceSettings.from(model, new TtsModelSettings());
        var profile = voice.profile(directory, 1.2f, 0);

        assertEquals(Zonos3VoiceSettings.DEFAULT_PRESET, voice.preset());
        assertEquals(ZonosVoiceMode.TEXT_ONLY, profile.mode());
        assertEquals("Meilin", profile.voiceId());
        assertEquals("", voice.activeSample());
        assertTrue(profile.controls().isEmpty());
    }

    @Test
    void aModelWithoutADefaultVoiceFallsBackToItsBundledClip() {
        TtsModelInfo model = new TtsModelInfo();
        model.bundledVoiceSample = "voice-zh-03.wav";

        Zonos3VoiceSettings voice = Zonos3VoiceSettings.from(model, new TtsModelSettings());
        var profile = voice.profile(directory, 1.2f, 0);

        assertEquals(Zonos3VoiceSettings.CUSTOM, voice.preset());
        assertEquals(ZonosVoiceMode.AUDIO_ONLY, profile.mode());
        assertEquals("", profile.voiceId());
        assertEquals(directory.resolve("voice-zh-03.wav").toString(), profile.voiceSample());
        assertTrue(profile.controls().isEmpty());
    }

    @Test
    void aPreviouslySelectedLibrarySampleTakesPrecedenceOverTheModelDefault() {
        TtsModelInfo model = new TtsModelInfo();
        model.defaultVoiceId = "Meilin";
        TtsModelSettings settings = new TtsModelSettings();
        settings.selectedVoiceSample = "my-reference.wav";

        Zonos3VoiceSettings voice = Zonos3VoiceSettings.from(model, settings);
        var profile = voice.profile(directory, 1.0f, 0);

        assertEquals(Zonos3VoiceSettings.CUSTOM, voice.preset());
        assertEquals("my-reference.wav", voice.activeSample());
        assertEquals(directory.resolve("my-reference.wav").toString(), profile.voiceSample());
    }

    @Test
    void theRuntimeModeIsDerivedFromTheClipAndControls() {
        Zonos3VoiceSettings plainClip = new Zonos3VoiceSettings(
                Zonos3VoiceSettings.CUSTOM, "", "", "", "reference.wav", Map.of());
        Zonos3VoiceSettings steeredClip = new Zonos3VoiceSettings(
                Zonos3VoiceSettings.CUSTOM, "", "", "", "reference.wav", Map.of("calm", 4.0f));
        Zonos3VoiceSettings builtInBase = new Zonos3VoiceSettings(
                Zonos3VoiceSettings.CUSTOM, "", "teen_girl", "Meilin", "", Map.of("age", -1.5f));

        assertEquals(ZonosVoiceMode.AUDIO_ONLY, plainClip.profile(directory, 1.0f, 0).mode());
        assertEquals(ZonosVoiceMode.AUDIO_TEXT, steeredClip.profile(directory, 1.0f, 0).mode());
        assertEquals(ZonosVoiceMode.TEXT_ONLY, builtInBase.profile(directory, 1.0f, 0).mode());
    }

    @Test
    void savedVoicesSurvivePersistenceWithoutAStoredMode() throws Exception {
        TtsModelSettings settings = new TtsModelSettings();
        settings.zonos3 = new Zonos3VoiceSettings(Zonos3VoiceSettings.CUSTOM, "",
                "", "", "reference.wav", Map.of("calm", 4.0f, "pitch", 1.0f));

        TtsModelSettings.save(directory, settings);
        TtsModelSettings loaded = TtsModelSettings.load(directory);
        var profile = loaded.zonos3.profile(directory, 1.0f, 0);

        assertEquals(ZonosVoiceMode.AUDIO_TEXT, profile.mode());
        assertEquals("reference.wav", loaded.zonos3.activeSample());
        assertEquals(Map.of("calm", 4.0f, "pitch", 1.0f), profile.controls());
        String stored = Files.readString(directory.resolve("model-settings.json"));
        assertFalse(stored.contains("\"mode\""), "voice modes are runtime facts, not saved state");
    }

    @Test
    void aBuiltInBaseKeepsItsVoiceAndControlsForSynthesis() {
        Zonos3VoiceSettings voice = new Zonos3VoiceSettings(
                Zonos3VoiceSettings.CUSTOM, "", "teen_girl", "Meilin", "", Map.of("age", -1.5f, "pitch", 1.0f));
        var profile = voice.profile(directory, 1.0f, 0);

        assertEquals(ZonosVoiceMode.TEXT_ONLY, profile.mode());
        assertEquals("Meilin", profile.voiceId());
        assertEquals(Map.of("age", -1.5f, "pitch", 1.0f), profile.controls());
    }

    @Test
    void aReferenceClipAlwaysWinsOverACarriedBuiltInVoice() {
        Zonos3VoiceSettings voice = new Zonos3VoiceSettings(
                Zonos3VoiceSettings.CUSTOM, "", "teen_girl", "Meilin", "reference.wav", Map.of());
        var profile = voice.profile(directory, 1.0f, 0);

        assertEquals(ZonosVoiceMode.AUDIO_ONLY, profile.mode());
        assertEquals("", profile.voiceId());
        assertEquals("", voice.basePreset());
    }

    @Test
    void anAudioBuiltInPresetKeepsItsSelectionButUsesOnlyTheClip() {
        Zonos3VoiceSettings voice = new Zonos3VoiceSettings(
                "my_audio_preset", "My audio", "my_audio_preset", "Meilin", "voice-en-01.wav",
                Map.of("deep", 3.0f));
        var profile = voice.profile(directory, 1.0f, 0);

        assertEquals("my_audio_preset", voice.preset());
        assertEquals("", voice.basePreset());
        assertEquals("", voice.voiceId());
        assertEquals("voice-en-01.wav", voice.activeSample());
        assertEquals(ZonosVoiceMode.AUDIO_TEXT, profile.mode());
        assertEquals(Map.of("deep", 3.0f), profile.controls());
    }

    @Test
    void sampleNamesCannotEscapeTheVoiceLibrary() {
        Zonos3VoiceSettings voice = new Zonos3VoiceSettings(
                Zonos3VoiceSettings.CUSTOM, "", "", "", "../outside.wav", Map.of());

        assertNull(voice.samplePath(directory));
        assertNull(voice.samplePath(null));
    }

    @Test
    void userPresetSelectionsRoundTripThroughTheirPrefix() {
        String selection = Zonos3VoiceSettings.userPreset("user-1");

        assertEquals("user:user-1", selection);
        assertEquals("user-1", Zonos3VoiceSettings.userId(selection));
        assertEquals("", Zonos3VoiceSettings.userId("teen_girl"));
        assertEquals("", Zonos3VoiceSettings.userId(Zonos3VoiceSettings.CUSTOM));
    }
}
