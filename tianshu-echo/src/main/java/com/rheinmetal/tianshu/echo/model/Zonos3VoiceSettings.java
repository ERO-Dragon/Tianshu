package com.rheinmetal.tianshu.echo.model;

import com.rheinmetal.tianshu.echo.runtime.TtsVoiceProfile;
import com.rheinmetal.tianshu.echo.runtime.ZonosVoiceMode;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Immutable, model-specific voice-panel state staged by the settings transaction.
 *
 * <p>The player picks a voice; the panel no longer stores a mode. A reference clip means the voice is audio
 * conditioned, controls present means it is steered, and {@link ZonosVoiceMode} is derived from those two facts
 * for the backend. {@code basePreset} only matters for {@link #CUSTOM}: it names the built-in voice the player
 * started from, while a custom audio voice leaves it blank.</p>
 */
public record Zonos3VoiceSettings(
        String preset,
        String presetName,
        String basePreset,
        String voiceId,
        String referenceSample,
        Map<String, Float> controls
) {
    public static final String CUSTOM = "custom";
    public static final String DEFAULT_PRESET = "default";
    private static final String USER_PREFIX = "user:";

    public Zonos3VoiceSettings {
        preset = clean(preset);
        presetName = clean(presetName);
        basePreset = clean(basePreset);
        voiceId = clean(voiceId);
        referenceSample = clean(referenceSample);
        if (!referenceSample.isEmpty()) {
            // The clip is the identity. Keeping a built-in voice beside it would leave two answers to "who speaks".
            basePreset = "";
            voiceId = "";
        }
        Map<String, Float> normalized = new LinkedHashMap<>();
        if (controls != null) {
            controls.forEach((id, value) -> {
                if (id != null && !id.isBlank() && value != null && Float.isFinite(value) && value != 0f) {
                    normalized.put(id.trim(), value);
                }
            });
        }
        controls = Collections.unmodifiableMap(normalized);
    }

    /** The voice applied when a model has no stored ZONOS3 choice yet: its own default voice, unsteered. */
    public static Zonos3VoiceSettings from(TtsModelInfo model, TtsModelSettings settings) {
        if (settings == null) settings = new TtsModelSettings();
        if (settings.zonos3 != null) return settings.zonos3;
        String selectedSample = clean(settings.selectedVoiceSample);
        if (!selectedSample.isEmpty()) {
            return new Zonos3VoiceSettings(CUSTOM, "", "", "", selectedSample, Map.of());
        }
        String voice = model == null ? "" : clean(model.defaultVoiceId);
        if (!voice.isEmpty()) {
            return new Zonos3VoiceSettings(DEFAULT_PRESET, "", DEFAULT_PRESET, voice, "", Map.of());
        }
        // A model without a named default voice still gets its bundled clip rather than an empty identity.
        String sample = model == null ? "" : clean(model.bundledVoiceSample);
        return new Zonos3VoiceSettings(CUSTOM, "", "", "", sample, Map.of());
    }

    /** The selection value that identifies a player's own preset inside the combined voice selector. */
    public static String userPreset(String id) {
        return USER_PREFIX + clean(id);
    }

    /** The stored preset id of a player preset selection, or {@code ""} when it is not one. */
    public static String userId(String selection) {
        String value = clean(selection);
        return value.startsWith(USER_PREFIX) ? value.substring(USER_PREFIX.length()) : "";
    }

    public boolean isCustom() {
        return CUSTOM.equals(preset);
    }

    /** The reference clip name, or {@code ""} for a built-in voice. */
    public String activeSample() {
        return referenceSample;
    }

    /** Derived from the identity and steering the request actually carries. */
    public ZonosVoiceMode mode() {
        return ZonosVoiceMode.impliedBy(null, referenceSample, controls);
    }

    /** Only names in the voice library may be used. Leave missing files to the backend's typed failure path. */
    public Path samplePath(Path library) {
        String name = activeSample();
        if (name.isBlank() || library == null) return null;
        try {
            Path relative = Path.of(name);
            if (relative.getRoot() != null || relative.getNameCount() != 1 || !name.equals(relative.toString())
                    || name.equals(".") || name.equals("..")) return null;
            return library.resolve(relative);
        } catch (InvalidPathException invalid) {
            return null;
        }
    }

    public TtsVoiceProfile profile(Path library, float speed, int speakerId) {
        ZonosVoiceMode mode = mode();
        Path sample = samplePath(library);
        return new TtsVoiceProfile(mode.requiresReference() ? "" : voiceId, speed, speakerId,
                sample == null ? "" : sample.toString(), null, 1, "", controls, mode);
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }
}
