package com.rheinmetal.tianshu.echo.runtime;

/** Identifies one lifetime of a logical speech key, including re-opened streams that reuse that key. */
public record TtsSpeechSessionRef(TtsSpeechSessionKey key, long generation) {
    public TtsSpeechSessionRef {
        if (key == null) {
            throw new IllegalArgumentException("TTS speech session key is required");
        }
        if (generation <= 0L) {
            throw new IllegalArgumentException("TTS speech session generation must be positive");
        }
    }
}
