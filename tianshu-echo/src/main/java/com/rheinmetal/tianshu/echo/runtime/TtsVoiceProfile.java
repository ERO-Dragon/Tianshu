package com.rheinmetal.tianshu.echo.runtime;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * What a request asks the voice to be.
 *
 * <p>Three ways of describing a voice travel together because a backend may honour one and not the others: a
 * reference clip it clones from, a set of named controls it steers, and a speaking rate every backend applies. The
 * seven-argument and four-argument forms stay for the callers that carry no controls, so adding a control surface did
 * not force every construction site to learn about it.</p>
 */
public record TtsVoiceProfile(
        String voiceId,
        float speed,
        int speakerId,
        String voiceSample,
        float[] referenceAudio,
        int referenceSampleRate,
        String referenceText,
        TtsVoiceMode mode,
        Map<String, Float> controls
) {
    public TtsVoiceProfile(String voiceId, float speed, int speakerId, String voiceSample) {
        this(voiceId, speed, speakerId, voiceSample, new float[0], 1, "", null, Map.of());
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
        this(voiceId, speed, speakerId, voiceSample, referenceAudio, referenceSampleRate, referenceText, null, Map.of());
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
        mode = mode == null ? TtsVoiceMode.impliedBy(referenceAudio, controls) : mode;
    }

    public static TtsVoiceProfile defaults() {
        return new TtsVoiceProfile("", 1.0f, 0, "", new float[0], 1, "", TtsVoiceMode.TEXT, Map.of());
    }

    @Override
    public float[] referenceAudio() {
        return referenceAudio.clone();
    }
}
