package com.rheinmetal.tianshu.echo.synthesis;

public enum TtsBackendType {
    SHERPA,
    SHERPA_POCKET,
    MOSS,
    POCKET,
    ZONOS3,
    /** No model files: the provider answers with audio over the network. */
    CLOUD;

    public boolean autoregressive() {
        return this == MOSS || this == POCKET || this == SHERPA_POCKET || this == ZONOS3;
    }

    /** Whether the scheduler can choose between full and incremental decoding for live playback. */
    public boolean supportsAdaptiveStreaming() {
        return this == MOSS || this == POCKET || this == ZONOS3;
    }
}
