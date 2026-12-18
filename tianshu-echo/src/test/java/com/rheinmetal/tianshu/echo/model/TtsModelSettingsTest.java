package com.rheinmetal.tianshu.echo.model;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.UncheckedIOException;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class TtsModelSettingsTest {
    @TempDir Path directory;

    @Test
    void unwritableModelSettingsAreReportedToCaller() throws Exception {
        Path model = directory.resolve("not-a-directory");
        Files.writeString(model, "keep");
        assertThrows(UncheckedIOException.class, () -> TtsModelSettings.save(model, new TtsModelSettings()));
        assertEquals("keep", Files.readString(model));
    }

    @Test
    void replacingSettingsPreservesValuesAndLeavesNoStagingFile() throws Exception {
        TtsModelSettings.save(directory, new TtsModelSettings());
        var settings = new TtsModelSettings();
        settings.speed = 1.5;
        settings.speakerId = 2;
        settings.selectedVoiceSample = "voice.wav";
        TtsModelSettings.save(directory, settings);
        var loaded = TtsModelSettings.load(directory);
        assertEquals(1.5, loaded.speed);
        assertEquals(2, loaded.speakerId);
        assertEquals("voice.wav", loaded.selectedVoiceSample);
        try (var files = Files.list(directory)) { assertEquals(1, files.count()); }
    }

    @Test
    void malformedSettingsUseTheDefaults() throws Exception {
        Files.writeString(directory.resolve("model-settings.json"), "{ not json");
        assertEquals(0, TtsModelSettings.load(directory).speakerId);
    }

    @Test
    void legacyBuiltInVoiceSettingsMigrateIntoTheCustomPresetState() throws Exception {
        Files.writeString(directory.resolve("model-settings.json"), """
                {
                  "zonos3": {
                    "mode": "TEXT_ONLY",
                    "baseSource": "BUILT_IN",
                    "voiceId": "Haoran",
                    "baseSample": "",
                    "referenceSample": "",
                    "preset": "bright_young",
                    "controls": {"age": -1.4, "pitch": 1.2}
                  }
                }
                """);

        TtsModelSettings loaded = TtsModelSettings.load(directory);

        assertEquals(Zonos3VoiceSettings.CUSTOM, loaded.zonos3.preset());
        assertEquals("Haoran", loaded.zonos3.voiceId());
        assertEquals("", loaded.zonos3.basePreset());
        assertEquals(Map.of("age", -1.4f, "pitch", 1.2f), loaded.zonos3.controls());
    }

    @Test
    void legacyReferenceVoiceSettingsKeepTheirAudioAndActiveControls() throws Exception {
        Files.writeString(directory.resolve("model-settings.json"), """
                {
                  "zonos3": {
                    "mode": "AUDIO_TEXT",
                    "baseSource": "BUILT_IN",
                    "voiceId": "Haoran",
                    "baseSample": "",
                    "referenceSample": "my-reference.wav",
                    "preset": "",
                    "controls": {"calm": 2.0}
                  }
                }
                """);

        TtsModelSettings loaded = TtsModelSettings.load(directory);

        assertEquals("my-reference.wav", loaded.zonos3.referenceSample());
        assertEquals("", loaded.zonos3.voiceId());
        assertEquals(Map.of("calm", 2f), loaded.zonos3.controls());
    }

    @Test
    void legacyLibraryBaseSampleMigratesAsTheCustomVoiceIdentity() throws Exception {
        Files.writeString(directory.resolve("model-settings.json"), """
                {
                  "zonos3": {
                    "mode": "TEXT_ONLY",
                    "baseSource": "LIBRARY_SAMPLE",
                    "voiceId": "",
                    "baseSample": "library-reference.wav",
                    "referenceSample": "",
                    "preset": "",
                    "controls": {"happy": 1.5}
                  }
                }
                """);

        TtsModelSettings loaded = TtsModelSettings.load(directory);

        assertEquals("library-reference.wav", loaded.zonos3.referenceSample());
        assertEquals(Map.of("happy", 1.5f), loaded.zonos3.controls());
    }
}
