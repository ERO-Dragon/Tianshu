package com.rheinmetal.tianshu.ia.contract;

import com.rheinmetal.tianshu.protocol.ITianshuPayload;

public record AsrSpeechActivityPayload(
        boolean speaking,
        long sessionId,
        long occurredAtMillis,
        long occurredAtNanos
) implements ITianshuPayload {
    public AsrSpeechActivityPayload(boolean speaking, long sessionId, long occurredAtMillis) {
        this(speaking, sessionId, occurredAtMillis, System.nanoTime());
    }

    public AsrSpeechActivityPayload {
        occurredAtMillis = occurredAtMillis > 0L ? occurredAtMillis : System.currentTimeMillis();
        occurredAtNanos = occurredAtNanos == 0L ? System.nanoTime() : occurredAtNanos;
    }

    public static AsrSpeechActivityPayload speaking(long sessionId) {
        return now(true, sessionId);
    }

    public static AsrSpeechActivityPayload silent(long sessionId) {
        return now(false, sessionId);
    }

    private static AsrSpeechActivityPayload now(boolean speaking, long sessionId) {
        return new AsrSpeechActivityPayload(speaking, sessionId, System.currentTimeMillis(), System.nanoTime());
    }
}
