package com.rheinmetal.tianshu.echo.runtime;

import java.util.Map;

/**
 * The voice panel's three modes, and which of a voice's two conditioning sources each one lets through.
 *
 * <p>The modes exist because the two sources are not interchangeable. A reference clip fixes the speaker, so a control
 * that moves the speaker would pull the voice away from it — "the clone failed, but nothing reported an error". The
 * modes are what stop that from being something a caller can do by accident, and they are explicit state rather than
 * something inferred per request: an empty clip can mean "not chosen yet" or "built from controls alone", and the two
 * deserve different treatment.</p>
 */
public enum ZonosVoiceMode {
    /** The reference clip alone; no control takes effect. */
    AUDIO_ONLY,
    /** Controls alone may be used, and all of them; a clip is optional and, when present, supplies the identity. */
    TEXT_ONLY,
    /** The reference clip plus the controls that do not move the speaker. */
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
