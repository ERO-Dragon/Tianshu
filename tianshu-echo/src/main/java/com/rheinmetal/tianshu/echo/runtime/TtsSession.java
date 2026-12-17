package com.rheinmetal.tianshu.echo.runtime;

public final class TtsSession {
    private final TtsRequest request;
    private final long createdAtMillis;
    private volatile TtsSessionState state;
    private volatile TtsFailure failure;

    public TtsSession(TtsRequest request) {
        this.request = request;
        this.createdAtMillis = System.currentTimeMillis();
        this.state = TtsSessionState.CREATED;
    }

    public TtsRequest request() {
        return request;
    }

    public long createdAtMillis() {
        return createdAtMillis;
    }

    public TtsSessionState state() {
        return state;
    }

    public synchronized void transition(TtsSessionState state) {
        if (state == null || isTerminal()) {
            return;
        }
        this.state = state;
    }

    public synchronized void complete() {
        tryComplete();
    }

    synchronized boolean tryComplete() {
        if (!isTerminal()) {
            this.state = TtsSessionState.COMPLETED;
            return true;
        }
        return false;
    }

    public synchronized void fail(TtsFailure failure) {
        tryFail(failure);
    }

    synchronized boolean tryFail(TtsFailure failure) {
        if (isTerminal()) {
            return false;
        }
        this.failure = failure == null ? TtsFailure.of(TtsFailureCode.UNKNOWN, "") : failure;
        this.state = TtsSessionState.FAILED;
        return true;
    }

    public synchronized void cancel(String reason) {
        tryCancel(reason);
    }

    synchronized boolean tryCancel(String reason) {
        if (isTerminal()) {
            return false;
        }
        this.failure = TtsFailure.of(TtsFailureCode.CANCELLED, reason == null ? "" : reason);
        this.state = TtsSessionState.CANCELLED;
        return true;
    }

    public boolean isTerminal() {
        return state == TtsSessionState.COMPLETED || state == TtsSessionState.CANCELLED || state == TtsSessionState.FAILED;
    }

    public TtsFailure failure() {
        return failure;
    }
}
