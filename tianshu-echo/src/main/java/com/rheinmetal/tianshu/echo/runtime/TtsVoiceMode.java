package com.rheinmetal.tianshu.echo.runtime;

/**
 * Which of a voice's two conditioning sources a request uses.
 *
 * <p>The model reads a reference clip and a set of voice controls through different paths, and they are not
 * interchangeable: a control that edits the speaker cannot be applied to a clip the model only heard as an embedding,
 * and a clip alone cannot be steered. Naming the combination keeps a stale clip from silently overriding the sliders,
 * or the reverse, when a voice entry is edited between requests.</p>
 */
public enum TtsVoiceMode {
    /** The reference clip conditions the voice; the controls are ignored. */
    REFERENCE,
    /** Only the controls condition the voice; any stored clip is ignored. */
    TEXT,
    /** The clip plus the controls it is compatible with. */
    REFERENCE_AND_TEXT;

    /** The mode implied by what a profile actually carries, so a profile without one is never ambiguous. */
    public static TtsVoiceMode impliedBy(float[] referenceAudio, java.util.Map<String, Float> controls) {
        boolean hasClip = referenceAudio != null && referenceAudio.length > 0;
        boolean hasControls = controls != null && controls.values().stream().anyMatch(value -> value != null && value != 0.0f);
        if (!hasClip) {
            return TEXT;
        }
        return hasControls ? REFERENCE_AND_TEXT : REFERENCE;
    }

    public boolean usesReference() {
        return this != TEXT;
    }

    public boolean usesControls() {
        return this != REFERENCE;
    }
}
