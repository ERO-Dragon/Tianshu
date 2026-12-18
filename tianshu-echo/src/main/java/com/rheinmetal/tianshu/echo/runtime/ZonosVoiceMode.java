package com.rheinmetal.tianshu.echo.runtime;

import java.util.Map;

/**
 * The runtime shape of a voice request, and which of its two conditioning sources each shape lets through.
 *
 * <p>The player picks a voice and, optionally, controls; this enum is derived from what the resulting profile carries
 * and is not stored in the panel's settings. The shapes exist because the two sources are not interchangeable: a
 * voice is either a reference clip or a built-in model voice, and the clip-only shape applies no controls at all.</p>
 */
public enum ZonosVoiceMode {
    /** The reference clip alone; no control takes effect. */
    AUDIO_ONLY,
    /** A built-in model voice plus the controls; the text-only mode never takes a reference clip. */
    TEXT_ONLY,
    /** The reference clip plus the controls. */
    AUDIO_TEXT;

    /**
     * The mode implied by what a profile actually carries.
     *
     * <p>The clip can arrive as decoded samples or as a path to a file the backend will load, so both count: a profile
     * built from a stored voice entry carries the path, and reading only the samples would quietly turn it into a
     * control-only request.</p>
     */
    public static ZonosVoiceMode impliedBy(float[] referenceAudio, String voiceSample, Map<String, Float> controls) {
        boolean hasClip = (referenceAudio != null && referenceAudio.length > 0)
                || (voiceSample != null && !voiceSample.isBlank());
        if (!hasClip) {
            return TEXT_ONLY;
        }
        boolean steered = controls != null
                && controls.values().stream().anyMatch(value -> value != null && value != 0.0f);
        return steered ? AUDIO_TEXT : AUDIO_ONLY;
    }

    /** Whether the clip is what gives this mode a speaker, which makes a missing clip an error rather than a choice. */
    public boolean requiresReference() {
        return this != TEXT_ONLY;
    }

    /** Whether any control takes effect. The clip-only mode ignores them by construction. */
    public boolean usesControls() {
        return this != AUDIO_ONLY;
    }
}
