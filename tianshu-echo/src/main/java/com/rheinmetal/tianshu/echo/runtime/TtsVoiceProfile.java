package com.rheinmetal.tianshu.echo.runtime;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * What a request asks the voice to be.
 *
 * <p>Four ways of describing a voice travel together because a backend may honour one and not the others: a name, a
 * reference clip it clones from, a set of named controls it steers, and a speaking rate every backend applies. The
 * component order and the mode follow the ZONOS3 backend's design: {@code controls} first, then the mode that decides
 * which of them take effect.</p>
 *
 * <p>The seven-argument and four-argument forms stay for the callers that carry no controls, so adding a control
 * surface did not force every construction site to learn about it.</p>
 */
public record TtsVoiceProfile(
        String voiceId,
        float speed,
        int speakerId,
        String voiceSample,
        float[] referenceAudio,
        int referenceSampleRate,
        String referenceText,
        Map<String, Float> controls,
        ZonosVoiceMode mode
) {
    public TtsVoiceProfile(String voiceId, float speed, int speakerId, String voiceSample) {
        this(voiceId, speed, speakerId, voiceSample, new float[0], 1, "", Map.of(), null);
    }

    public TtsVoiceProfile(
            String voiceId,
            float speed,
            int speakerId,
            String voiceSample,
            float[] referenceAudio,
            int referenceSampleRate,
            String referenceText
    ) {
        this(voiceId, speed, speakerId, voiceSample, referenceAudio, referenceSampleRate, referenceText, Map.of(), null);
    }

    public TtsVoiceProfile {
        voiceId = voiceId == null ? "" : voiceId.trim();
        speed = !Float.isFinite(speed) || speed <= 0.0f ? 1.0f : Math.max(0.1f, Math.min(5.0f, speed));
        speakerId = Math.max(0, speakerId);
        voiceSample = voiceSample == null ? "" : voiceSample.trim();
        referenceAudio = referenceAudio == null ? new float[0] : referenceAudio.clone();
        referenceSampleRate = Math.max(1, referenceSampleRate);
        referenceText = referenceText == null ? "" : referenceText.trim();
        Map<String, Float> normalized = new LinkedHashMap<>();
        if (controls != null) {
            controls.forEach((name, value) -> {
                if (name != null && !name.isBlank() && value != null && Float.isFinite(value)) {
                    normalized.put(name.trim(), value);
                }
            });
        }
        controls = Collections.unmodifiableMap(normalized);
        // A stored voice entry carries a path, not samples, so the path has to count when inferring the mode.
        mode = mode == null ? ZonosVoiceMode.impliedBy(referenceAudio, voiceSample, controls) : mode;
    }

    public static TtsVoiceProfile defaults() {
        return new TtsVoiceProfile("", 1.0f, 0, "", new float[0], 1, "", Map.of(), ZonosVoiceMode.TEXT_ONLY);
    }

    @Override
    public float[] referenceAudio() {
        return referenceAudio.clone();
    }

    /** Whether this profile names a clip at all, decoded or still on disk. */
    public boolean hasReferenceClip() {
        return referenceAudio.length > 0 || !voiceSample.isBlank();
    }

    /**
     * Returns a request-local profile with the supplied axis values overlaid on this profile's controls.
     * An explicit zero clears an axis, while an absent axis retains its base value.
     */
    public TtsVoiceProfile withControlOverrides(Map<String, Float> overrides) {
        if (overrides == null || overrides.isEmpty()) {
            return this;
        }
        Map<String, Float> merged = new LinkedHashMap<>(controls);
        overrides.forEach((axis, value) -> {
            if (axis == null || axis.isBlank() || value == null || !Float.isFinite(value)) {
                throw new IllegalArgumentException("control overrides require a named axis and finite value");
            }
            String name = axis.trim();
            if (value == 0.0f) {
                merged.remove(name);
            } else {
                merged.put(name, value);
            }
        });
        return new TtsVoiceProfile(voiceId, speed, speakerId, voiceSample, referenceAudio, referenceSampleRate,
                referenceText, merged, null);
    }
}
