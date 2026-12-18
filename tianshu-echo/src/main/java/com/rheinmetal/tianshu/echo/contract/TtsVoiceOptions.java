package com.rheinmetal.tianshu.echo.contract;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Optional voice overrides attached to one synthesis request. For a streaming speech session, the first packet's
 * options are used for the whole session.
 *
 * <p>{@code controls} is supported only by ZONOS3 and contains delivery or mood axes. Values use the same normalized
 * percentages as the voice panel: bipolar axes run from -100 to 100 with zero at the centre, and unipolar axes run
 * from 0 to 100. The speech module converts them to the model's raw values; callers never supply those ranges.</p>
 *
 * <p>Supplied axes override the selected voice's configured values for this request, absent axes retain their current
 * values, and zero clears that axis.</p>
 */
public record TtsVoiceOptions(
        String voiceId,
        Float speed,
        Integer speakerId,
        /** Request-local ZONOS3 delivery and mood axes, expressed as normalized panel percentages. */
        Map<String, Float> controls
) {
    private static final float MIN_SPEED = 0.1F;
    private static final float MAX_SPEED = 5.0F;

    public TtsVoiceOptions {
        voiceId = voiceId == null ? "" : voiceId.trim();
        if (speed != null && (speed < MIN_SPEED || speed > MAX_SPEED || !Float.isFinite(speed))) {
            throw new IllegalArgumentException("TTS speed override must be between 0.1 and 5.0");
        }
        if (speakerId != null && speakerId < 0) {
            throw new IllegalArgumentException("TTS speaker override cannot be negative");
        }
        Map<String, Float> normalized = new LinkedHashMap<>();
        if (controls != null) {
            controls.forEach((axis, value) -> {
                String name = axis == null ? "" : axis.trim();
                if (name.isEmpty()) {
                    throw new IllegalArgumentException("TTS control axis name cannot be empty");
                }
                if (value == null || !Float.isFinite(value)) {
                    throw new IllegalArgumentException("TTS control axis value must be finite: " + name);
                }
                if (normalized.putIfAbsent(name, value) != null) {
                    throw new IllegalArgumentException("TTS control axis is specified more than once: " + name);
                }
            });
        }
        controls = Collections.unmodifiableMap(normalized);
    }

    /** Keeps source compatibility for callers that only provide voice, speed and speaker. */
    public TtsVoiceOptions(String voiceId, Float speed, Integer speakerId) {
        this(voiceId, speed, speakerId, Map.of());
    }

    public static TtsVoiceOptions defaults() {
        return new TtsVoiceOptions("", null, null, Map.of());
    }
}
