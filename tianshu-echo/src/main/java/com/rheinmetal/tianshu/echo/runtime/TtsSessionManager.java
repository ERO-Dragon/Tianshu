package com.rheinmetal.tianshu.echo.runtime;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The live sessions of this runtime.
 *
 * <p>It holds a session only while that session can still change. Keeping finished ones was the one unbounded
 * structure in the module: a session is created per sentence and its request carries the whole text, so a long
 * play session accumulated every line ever spoken. A terminal session has nothing left to stop, so nothing
 * that reads this map needs it to stay.</p>
 */
public final class TtsSessionManager {
    private final Set<TtsSession> sessions = new LinkedHashSet<>();
    private TtsSession active;

    public synchronized TtsSession create(TtsRequest request) {
        TtsSession session = new TtsSession(request);
        sessions.add(session);
        return session;
    }

    public synchronized void activate(TtsSession session) {
        if (session != null && !session.isTerminal()) {
            active = session;
        }
    }

    public synchronized Optional<TtsSession> active() {
        return Optional.ofNullable(active);
    }

    public synchronized Optional<TtsSession> cancel(String requestId, String reason) {
        if (requestId == null || requestId.isBlank()) {
            return Optional.empty();
        }
        String normalized = requestId.trim();
        TtsSession session = sessions.stream()
                .filter(candidate -> candidate.request().requestId().equals(normalized))
                .findFirst()
                .orElse(null);
        return cancel(session, reason);
    }

    public synchronized Optional<TtsSession> cancel(TtsSession session, String reason) {
        if (session == null) {
            return Optional.empty();
        }
        if (!sessions.contains(session)) {
            return Optional.empty();
        }
        if (!session.tryCancel(reason)) {
            if (session.isTerminal()) {
                retire(session);
            }
            return Optional.empty();
        }
        retire(session);
        return Optional.of(session);
    }

    public synchronized List<TtsSession> cancelAll(String reason) {
        List<TtsSession> cancelled = new java.util.ArrayList<>();
        for (TtsSession session : sessions) {
            if (session.tryCancel(reason)) {
                cancelled.add(session);
            }
        }
        sessions.removeIf(TtsSession::isTerminal);
        if (active != null && active.isTerminal()) {
            active = null;
        }
        return cancelled;
    }

    public synchronized TtsSession complete(TtsSession session) {
        if (session != null) {
            session.tryComplete();
            if (session.isTerminal()) {
                retire(session);
            }
        }
        return session;
    }

    synchronized boolean completeIfTracked(TtsSession session) {
        if (!isTracked(session)) {
            return false;
        }
        if (!session.tryComplete()) {
            retire(session);
            return false;
        }
        retire(session);
        return true;
    }

    public synchronized void fail(TtsSession session, TtsFailure failure) {
        if (session != null) {
            session.tryFail(failure);
            if (session.isTerminal()) {
                retire(session);
            }
        }
    }

    synchronized boolean failIfTracked(TtsSession session, TtsFailure failure) {
        if (!isTracked(session)) {
            return false;
        }
        if (!session.tryFail(failure)) {
            retire(session);
            return false;
        }
        retire(session);
        return true;
    }

    private boolean isTracked(TtsSession session) {
        return session != null && sessions.contains(session);
    }

    private void retire(TtsSession session) {
        sessions.remove(session);
        if (active == session) {
            active = null;
        }
    }

    public synchronized void clear() {
        sessions.clear();
        active = null;
    }

    /**
     * How many sessions are still live. Package-visible so a test can assert the invariant this class exists
     * to keep — that a terminal session leaves the map — instead of trusting a comment.
     */
    synchronized int liveCount() {
        return sessions.size();
    }
}
