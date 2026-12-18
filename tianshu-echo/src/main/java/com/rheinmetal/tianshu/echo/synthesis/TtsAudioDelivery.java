package com.rheinmetal.tianshu.echo.synthesis;

/** Describes when the consumer can start using synthesized audio. */
public enum TtsAudioDelivery {
    /** Each chunk can enter the player as soon as it is ready. */
    PLAYBACK,
    /** Chunks stay queued until the entire playback batch is ready. */
    PREPARED_PLAYBACK,
    /** The caller receives a single complete result. */
    COMPLETE_RESULT
}
