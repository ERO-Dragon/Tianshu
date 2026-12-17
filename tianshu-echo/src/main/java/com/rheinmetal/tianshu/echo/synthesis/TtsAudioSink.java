package com.rheinmetal.tianshu.echo.synthesis;

@FunctionalInterface
public interface TtsAudioSink {
    void accept(byte[] audio);

    /** Whether the request owning this sink no longer needs synthesis work. */
    default boolean isCancellationRequested() {
        return false;
    }

    default TtsSynthesisMode preferredSynthesisMode() {
        return TtsSynthesisMode.FULL;
    }

    default TtsAudioDelivery delivery() {
        return TtsAudioDelivery.PLAYBACK;
    }

    default TtsPlaybackBufferEstimate playbackBufferEstimate() {
        return TtsPlaybackBufferEstimate.empty();
    }

    default void reportSynthesisMetrics(TtsSynthesisMetrics metrics) {
    }
}
