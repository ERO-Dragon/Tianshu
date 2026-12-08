package com.rheinmetal.tianshu.echo.synthesis;

public enum TtsBackendType {
    SHERPA,
    SHERPA_POCKET,
    MOSS,
    POCKET,
    /** No model files: the provider answers with audio over the network. */
    CLOUD;

    public boolean autoregressive() {
        return this == MOSS || this == POCKET || this == SHERPA_POCKET;
    }
}
