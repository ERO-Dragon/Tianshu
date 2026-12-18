package com.rheinmetal.tianshu.echo.model;

import com.rheinmetal.tianshu.echo.runtime.TtsVoiceProfile;
import com.rheinmetal.tianshu.echo.runtime.ZonosVoiceMode;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Immutable, model-specific voice-panel state staged by the settings transaction. */
public record Zonos3VoiceSettings(
        ZonosVoiceMode mode,
        BaseSource baseSource,
        String voiceId,
        String baseSample,
        String referenceSample,
        String preset,
        Map<String, Float> controls
) {
    public enum BaseSource {
        BUILT_IN,
        LIBRARY_SAMPLE
    }

    public Zonos3VoiceSettings {
        mode = mode == null ? ZonosVoiceMode.TEXT_ONLY : mode;
        baseSource = baseSource == null ? BaseSource.BUILT_IN : baseSource;
        voiceId = clean(voiceId);
        baseSample = clean(baseSample);
        referenceSample = clean(referenceSample);
        preset = clean(preset);
        Map<String, Float> normalized = new LinkedHashMap<>();
        if (controls != null) {
            controls.forEach((id, value) -> {
                if (id != null && !id.isBlank() && value != null && Float.isFinite(value)) {
                    normalized.put(id.trim(), value);
                }
            });
        }
        controls = Collections.unmodifiableMap(normalized);
    }

    public static Zonos3VoiceSettings from(TtsModelInfo model, TtsModelSettings settings) {
        if (settings == null) settings = new TtsModelSettings();
        if (settings.zonos3 != null) return settings.zonos3;
        String sample = clean(settings.selectedVoiceSample);
        return new Zonos3VoiceSettings(sample.isEmpty() ? ZonosVoiceMode.TEXT_ONLY : ZonosVoiceMode.AUDIO_ONLY,
                BaseSource.BUILT_IN, model.defaultVoiceId, "", sample, "", Map.of());
    }

    public boolean usesBuiltIn() {
        return mode == ZonosVoiceMode.TEXT_ONLY && baseSource == BaseSource.BUILT_IN;
    }

    public String activeSample() {
        if (usesBuiltIn()) return "";
        return mode.requiresReference() ? referenceSample : baseSample;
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
        Path sample = samplePath(library);
        return new TtsVoiceProfile(usesBuiltIn() ? voiceId : "", speed, speakerId,
                sample == null ? "" : sample.toString(), null, 1, "",
                mode.usesControls() ? controls : Map.of(), mode);
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }
}
