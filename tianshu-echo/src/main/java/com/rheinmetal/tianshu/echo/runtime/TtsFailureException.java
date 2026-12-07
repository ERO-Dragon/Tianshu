package com.rheinmetal.tianshu.echo.runtime;

public final class TtsFailureException extends RuntimeException {
    private final TtsFailureCode code;

    public TtsFailureException(TtsFailureCode code, String message) {
        this(code, message, null);
    }

    public TtsFailureException(TtsFailureCode code, String message, Throwable cause) {
        super(message == null ? "" : message, cause);
        this.code = code == null ? TtsFailureCode.UNKNOWN : code;
    }

    public TtsFailureCode code() {
        return code;
    }
}
