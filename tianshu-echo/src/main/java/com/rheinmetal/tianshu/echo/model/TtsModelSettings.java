package com.rheinmetal.tianshu.echo.model;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.rheinmetal.tianshu.model.ModelDownloadFileMover;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;

/**
 * Per-model playback settings of a TTS voice.
 *
 * <p>Speed, speaker and the selected voice sample are the synthesizer's parameters, so they live with the
 * module that owns the synthesizer. The file name stays {@code model-settings.json} inside the model
 * directory, which is what the previous host-owned container used — a model directory written by an older
 * build keeps working.</p>
 */
public final class TtsModelSettings {

    private static final String SETTINGS_FILE = "model-settings.json";
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private static final class LegacyZonos3Settings {
        String mode;
        String baseSource;
        String voiceId;
        String baseSample;
        String referenceSample;
        Map<String, Float> controls;
    }

    public double speed = 1.0;
    public int speakerId = 0;
    public String selectedVoiceSample = "";
    public Zonos3VoiceSettings zonos3;

    public static TtsModelSettings load(Path modelDir) {
        if (modelDir == null) {
            return new TtsModelSettings();
        }
        Path file = modelDir.resolve(SETTINGS_FILE);
        if (!Files.exists(file)) {
            return new TtsModelSettings();
        }
        try {
            JsonElement document = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8));
            if (!document.isJsonObject()) {
                return new TtsModelSettings();
            }
            JsonObject root = document.getAsJsonObject();
            TtsModelSettings result = GSON.fromJson(root, TtsModelSettings.class);
            if (result == null) return new TtsModelSettings();
            JsonElement storedVoice = root.get("zonos3");
            if (storedVoice != null && storedVoice.isJsonObject() && isLegacyZonos3(storedVoice.getAsJsonObject())) {
                LegacyZonos3Settings legacy = GSON.fromJson(storedVoice, LegacyZonos3Settings.class);
                result.zonos3 = migrateLegacyZonos3(legacy);
            }
            result.normalize();
            return result;
        } catch (Exception malformed) {
            return new TtsModelSettings();
        }
    }

    private static boolean isLegacyZonos3(JsonObject stored) {
        return stored.has("mode") || stored.has("baseSource") || stored.has("baseSample");
    }

    /** Converts the former mode-based record once into the current preset-oriented state. */
    private static Zonos3VoiceSettings migrateLegacyZonos3(LegacyZonos3Settings legacy) {
        if (legacy == null) return null;
        String mode = clean(legacy.mode).toUpperCase(Locale.ROOT);
        String source = clean(legacy.baseSource).toUpperCase(Locale.ROOT);
        String sample = switch (mode) {
            case "AUDIO_ONLY", "AUDIO_TEXT" -> clean(legacy.referenceSample);
            case "TEXT_ONLY" -> "LIBRARY_SAMPLE".equals(source) ? clean(legacy.baseSample) : "";
            default -> "";
        };
        if (!sample.isEmpty()) {
            Map<String, Float> controls = "AUDIO_ONLY".equals(mode) ? Map.of() : legacy.controls;
            return new Zonos3VoiceSettings(Zonos3VoiceSettings.CUSTOM, "", "", "", sample, controls);
        }
        if ("TEXT_ONLY".equals(mode) && "BUILT_IN".equals(source) && !clean(legacy.voiceId).isEmpty()) {
            return new Zonos3VoiceSettings(Zonos3VoiceSettings.CUSTOM, "", "", legacy.voiceId, "",
                    legacy.controls);
        }
        return null;
    }

    public static void save(Path modelDir, TtsModelSettings settings) {
        TtsModelSettings effective = settings == null ? new TtsModelSettings() : settings;
        Path staging = null;
        try {
            Files.createDirectories(modelDir);
            Path file = modelDir.resolve(SETTINGS_FILE);
            staging = Files.createTempFile(modelDir, ".model-settings-", ".tmp");
            Files.writeString(staging, GSON.toJson(effective), StandardCharsets.UTF_8);
            ModelDownloadFileMover.moveReplacing(staging, file);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        } finally {
            if (staging != null) {
                try {
                    Files.deleteIfExists(staging);
                } catch (IOException cleanupFailure) {
                    // The save result must not be replaced by a temporary-file cleanup error.
                    staging.toFile().deleteOnExit();
                }
            }
        }
    }

    /** Keeps settings loaded from older or hand-edited files safe before they reach a backend. */
    private void normalize() {
        if (!Double.isFinite(speed) || speed <= 0.0D) {
            speed = 1.0D;
        }
        speed = Math.max(0.1D, Math.min(5.0D, speed));
        speakerId = Math.max(0, speakerId);
        selectedVoiceSample = selectedVoiceSample == null ? "" : selectedVoiceSample.trim();
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }
}
