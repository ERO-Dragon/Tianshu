package com.rheinmetal.tianshu.echo.runtime;

import com.rheinmetal.tianshu.echo.contract.TtsPlaybackPlacement;
import com.rheinmetal.tianshu.protocol.Priority;

import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.PriorityQueue;

public final class TtsSpeechSessionCoordinator {
    private static final int MAX_PENDING_SESSIONS = 8;
    private final Map<TtsSpeechSessionRef, TtsSpeechSession> sessions = new HashMap<>();
    private final ArrayDeque<TtsSpeechSession> suspended = new ArrayDeque<>();
    private final PriorityQueue<TtsSpeechSession> pending = new PriorityQueue<>(
            Comparator.<TtsSpeechSession>comparingInt(session -> session.priority.weight())
                    .reversed()
                    .thenComparingLong(session -> session.admissionSequence)
    );
    private final ArrayDeque<Termination> terminations = new ArrayDeque<>();
    private TtsSpeechSession active;
    private SentenceWork currentWork;
    private long workSequence;
    private long admissionSequence;
    public synchronized Admission admit(TtsSpeechSessionRef ref, TtsPlaybackPlacement placement) {
        return admit(ref, placement, Priority.NORMAL);
    }

    public synchronized Admission admit(TtsSpeechSessionRef ref, TtsPlaybackPlacement placement, Priority priority) {
        if (ref == null) {
            throw new IllegalArgumentException("TTS speech session reference is required");
        }
        TtsSpeechSession existing = sessions.get(ref);
        if (existing != null) {
            return new Admission(AdmissionState.EXISTING, null, existing.ref);
        }

        TtsPlaybackPlacement effectivePlacement = placement == null
                ? TtsPlaybackPlacement.QUEUE_AFTER_SESSION
                : placement;
        if (effectivePlacement == TtsPlaybackPlacement.DROP_IF_BUSY && isBusy()) {
            return new Admission(AdmissionState.DROPPED, null, null);
        }
        if (pendingSessionCount() >= MAX_PENDING_SESSIONS) {
            return new Admission(AdmissionState.REJECTED, null, null);
        }
        TtsSpeechSession incoming = new TtsSpeechSession(ref, priority, ++admissionSequence);
        sessions.put(ref, incoming);
        if (active == null) {
            active = incoming;
            return new Admission(AdmissionState.ACCEPTED, null, ref);
        }

        return switch (effectivePlacement) {
            case DROP_IF_BUSY, QUEUE_AFTER_SESSION -> {
                pending.add(incoming);
                yield new Admission(AdmissionState.ACCEPTED, null, ref);
            }
            case INSERT_AFTER_SESSION -> {
                active.afterSession.addLast(incoming);
                yield new Admission(AdmissionState.ACCEPTED, null, ref);
            }
            case INSERT_AFTER_SENTENCE -> {
                if (currentWork == null) {
                    suspendActiveAndActivate(incoming);
                } else {
                    active.afterSentence.addLast(incoming);
                }
                yield new Admission(AdmissionState.ACCEPTED, null, ref);
            }
            case CANCEL_SENTENCE_AND_PLAY -> {
                SentenceWork cancelled = currentWork;
                currentWork = null;
                suspendActiveAndActivate(incoming);
                yield new Admission(AdmissionState.ACCEPTED, cancelled, ref);
            }
            case CANCEL_SESSION_AND_PLAY -> {
                SentenceWork cancelled = currentWork;
                currentWork = null;
                cancelActiveSession();
                active = incoming;
                yield new Admission(AdmissionState.ACCEPTED, cancelled, ref);
            }
        };
    }

    public synchronized void appendSentence(TtsSpeechSessionRef ref, String sentence) {
        TtsSpeechSession session = find(ref);
        if (session == null || session.cancelled || sentence == null || sentence.isBlank()) {
            return;
        }
        session.sentences.addLast(sentence.trim());
    }

    public synchronized void end(TtsSpeechSessionRef ref) {
        TtsSpeechSession session = find(ref);
        if (session == null) {
            return;
        }
        session.ended = true;
        if (session == active && currentWork == null && session.sentences.isEmpty() && session.reservedWorks.isEmpty()) {
            finishActive();
        }
    }

    public synchronized Optional<SentenceWork> reserveActiveBatch(int sentenceLimit) {
        if (active == null || currentWork == null || active.cancelled || active.sentences.isEmpty()) {
            return Optional.empty();
        }
        int limit = Math.max(1, sentenceLimit);
        StringBuilder text = new StringBuilder();
        for (int index = 0; index < limit && !active.sentences.isEmpty(); index++) {
            text.append(active.sentences.removeFirst());
        }
        if (text.isEmpty()) {
            return Optional.empty();
        }
        SentenceWork work = nextWork(active, text.toString());
        active.reservedWorks.addLast(work);
        return Optional.of(work);
    }

    public synchronized java.util.List<String> activePendingSentences() {
        if (active == null || active.cancelled || active.sentences.isEmpty()) {
            return java.util.List.of();
        }
        return java.util.List.copyOf(active.sentences);
    }

    public synchronized boolean markReservedReady(SentenceWork work) {
        if (work == null) {
            return false;
        }
        TtsSpeechSession session = find(work.sessionRef());
        if (session == null || session.cancelled || !session.reservedWorks.contains(work)) {
            return false;
        }
        session.readyWorks.add(work);
        return true;
    }

    public synchronized Optional<SentenceWork> poll() {
        if (currentWork != null) {
            return Optional.empty();
        }
        while (active != null) {
            if (activateBoundaryInsertion()) {
                continue;
            }
            if (!active.reservedWorks.isEmpty()) {
                if (!active.readyWorks.contains(active.reservedWorks.peekFirst())) {
                    return Optional.empty();
                }
                currentWork = active.reservedWorks.removeFirst();
                active.readyWorks.remove(currentWork);
                return Optional.of(currentWork);
            }
            if (!active.sentences.isEmpty()) {
                currentWork = nextWork(active, active.sentences.removeFirst());
                return Optional.of(currentWork);
            }
            if (active.ended || active.cancelled) {
                finishActive();
                continue;
            }
            return Optional.empty();
        }
        activatePending();
        return active == null ? Optional.empty() : poll();
    }

    public synchronized void complete(SentenceWork work) {
        if (work == null || !work.equals(currentWork)) {
            return;
        }
        currentWork = null;
        if (activateBoundaryInsertion()) {
            return;
        }
        if (active != null && active.ended && active.sentences.isEmpty() && active.reservedWorks.isEmpty()) {
            finishActive();
        }
    }

    public synchronized void clear() {
        sessions.values().forEach(session ->
                terminations.addLast(new Termination(session.ref, TerminationReason.CANCELLED)));
        sessions.clear();
        suspended.clear();
        pending.clear();
        active = null;
        currentWork = null;
    }

    public synchronized Optional<TtsSpeechSessionRef> activeRef() {
        return Optional.ofNullable(active == null ? null : active.ref);
    }

    public synchronized boolean cancel(TtsSpeechSessionRef ref) {
        TtsSpeechSession session = find(ref);
        if (session == null) {
            return false;
        }
        session.cancelled = true;
        session.sentences.clear();
        session.reservedWorks.clear();
        session.readyWorks.clear();
        detachFromParents(session);
        pending.remove(session);
        suspended.remove(session);
        if (active == session) {
            currentWork = null;
            cancelActiveSession();
            finishActive();
        } else {
            retire(session, TerminationReason.CANCELLED);
        }
        return true;
    }

    public synchronized java.util.List<Termination> drainTerminations() {
        java.util.List<Termination> drained = java.util.List.copyOf(terminations);
        terminations.clear();
        return drained;
    }

    private TtsSpeechSession find(TtsSpeechSessionRef ref) {
        return ref == null ? null : sessions.get(ref);
    }

    private boolean isBusy() {
        return active != null || currentWork != null || !pending.isEmpty() || !suspended.isEmpty();
    }

    private void suspendActiveAndActivate(TtsSpeechSession incoming) {
        TtsSpeechSession previous = active;
        if (previous != null && previous != incoming) {
            if (previous.resumable()) {
                suspended.push(previous);
            } else {
                retire(previous, previous.cancelled ? TerminationReason.CANCELLED : TerminationReason.COMPLETED);
            }
        }
        active = incoming;
    }

    private void retire(TtsSpeechSession session, TerminationReason reason) {
        if (session == null) {
            return;
        }
        promoteChildren(session);
        sessions.remove(session.ref, session);
        terminations.addLast(new Termination(session.ref, reason));
    }

    private void cancelActiveSession() {
        TtsSpeechSession cancelled = active;
        if (cancelled == null) {
            return;
        }
        cancelled.cancelled = true;
        cancelled.reservedWorks.clear();
        cancelled.readyWorks.clear();
        retire(cancelled, TerminationReason.CANCELLED);
        active = null;
    }

    private void finishActive() {
        TtsSpeechSession finished = active;
        active = null;
        if (finished != null) {
            sessions.remove(finished.ref, finished);
            terminations.addLast(new Termination(
                    finished.ref,
                    finished.cancelled ? TerminationReason.CANCELLED : TerminationReason.COMPLETED
            ));
            if (!finished.afterSession.isEmpty()) {
                TtsSpeechSession next = finished.afterSession.removeFirst();
                while (!finished.afterSession.isEmpty()) {
                    next.afterSession.addLast(finished.afterSession.removeFirst());
                }
                active = next;
                return;
            }
        }
        while (!suspended.isEmpty()) {
            TtsSpeechSession resumed = suspended.pop();
            if (resumed.resumable()) {
                active = resumed;
                return;
            }
            retire(resumed, resumed.cancelled ? TerminationReason.CANCELLED : TerminationReason.COMPLETED);
        }
        activatePending();
    }

    private void activatePending() {
        while (active == null && !pending.isEmpty()) {
            TtsSpeechSession next = pending.remove();
            if (!next.cancelled) {
                active = next;
            }
        }
    }

    private boolean activateBoundaryInsertion() {
        if (active == null || active.afterSentence.isEmpty()) {
            return false;
        }
        TtsSpeechSession incoming = active.afterSentence.removeFirst();
        while (!active.afterSentence.isEmpty()) {
            incoming.afterSession.addLast(active.afterSentence.removeFirst());
        }
        suspendActiveAndActivate(incoming);
        return true;
    }

    private void promoteChildren(TtsSpeechSession session) {
        session.reservedWorks.clear();
        session.readyWorks.clear();
        while (!session.afterSentence.isEmpty()) {
            pending.add(session.afterSentence.removeFirst());
        }
        while (!session.afterSession.isEmpty()) {
            pending.add(session.afterSession.removeFirst());
        }
    }

    private void detachFromParents(TtsSpeechSession session) {
        for (TtsSpeechSession candidate : sessions.values()) {
            if (candidate != session) {
                candidate.afterSentence.remove(session);
                candidate.afterSession.remove(session);
            }
        }
    }

    private int pendingSessionCount() {
        return Math.max(0, sessions.size() - (active == null ? 0 : 1));
    }

    private SentenceWork nextWork(TtsSpeechSession session, String text) {
        boolean firstBatch = !session.firstWorkIssued;
        session.firstWorkIssued = true;
        return new SentenceWork(session.ref, text, ++workSequence, firstBatch);
    }

    public enum AdmissionState {
        ACCEPTED,
        EXISTING,
        DROPPED,
        REJECTED
    }

    public record Admission(AdmissionState state, SentenceWork cancelledWork, TtsSpeechSessionRef sessionRef) {
        public boolean cancelledSentence() {
            return cancelledWork != null;
        }
    }

    public record SentenceWork(
            TtsSpeechSessionRef sessionRef,
            String text,
            long sequence,
            boolean firstBatch
    ) {
    }

    public enum TerminationReason {
        COMPLETED,
        CANCELLED
    }

    public record Termination(TtsSpeechSessionRef sessionRef, TerminationReason reason) {
    }
}
