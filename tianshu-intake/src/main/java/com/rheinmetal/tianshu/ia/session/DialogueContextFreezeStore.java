package com.rheinmetal.tianshu.ia.session;

import com.rheinmetal.tianshu.protocol.dialogue.context.DialogueContextAvailability;
import com.rheinmetal.tianshu.protocol.dialogue.context.DialogueContextFrame;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Keeps a bounded timeline of interaction frames and freezes the frame associated with each speech turn.
 *
 * <p>Protocol topics can be processed on different queues, so frames and speech marks are ordered by their
 * monotonic capture times rather than by delivery order. A turn remains available until it is consumed or ended.
 * The capacity bound handles abandoned runtime state without expiring a legitimate long speech turn.</p>
 */
public final class DialogueContextFreezeStore {
    private static final int MAX_ENTRIES = 64;

    private final List<ContextSample> contextHistory = new ArrayList<>();
    private final Map<Long, SpeechState> speechStates = new HashMap<>();
    private final Map<Long, FrozenContext> frozenContexts = new HashMap<>();

    /** Records a frame and reconciles it with active turns when its delivery arrived out of order. */
    public synchronized boolean observeContext(DialogueContextFrame frame, long observedAtNanos) {
        if (frame == null || observedAtNanos == 0L) {
            return false;
        }

        ContextSample sample = new ContextSample(frame, observedAtNanos);
        contextHistory.add(sample);
        contextHistory.sort((left, right) -> compareNanos(left.observedAtNanos(), right.observedAtNanos()));
        while (contextHistory.size() > MAX_ENTRIES) {
            contextHistory.remove(0);
        }

        boolean frozenContextChanged = false;
        for (Map.Entry<Long, FrozenContext> entry : frozenContexts.entrySet()) {
            FrozenContext frozen = entry.getValue();
            if (isWorldExit(frame) && !isAfter(frozen.speechStartedAtNanos(), observedAtNanos)) {
                DialogueContextFrame unavailable = frame.withSpeechStartedAtMillis(
                        frozen.frame().contextSnapshot().speechStartedAtMillis());
                entry.setValue(new FrozenContext(unavailable, frozen.speechStartedAtNanos(), observedAtNanos, true));
                frozenContextChanged = true;
            } else if (!isAfter(observedAtNanos, frozen.speechStartedAtNanos())
                    && (!frozen.hasObservedFrame() || isAfter(observedAtNanos, frozen.frameObservedAtNanos()))) {
                entry.setValue(new FrozenContext(
                        frame.withSpeechStartedAtMillis(frozen.frame().contextSnapshot().speechStartedAtMillis()),
                        frozen.speechStartedAtNanos(),
                        observedAtNanos,
                        true
                ));
                frozenContextChanged = true;
            }
        }
        return frozenContextChanged;
    }

    /** Freezes the newest known frame captured at or before this turn's speech start. */
    public synchronized void freeze(long sourceSessionId, long speechStartedAtNanos, long speechStartedAtMillis) {
        if (sourceSessionId <= 0L || speechStartedAtNanos == 0L || speechStates.containsKey(sourceSessionId)) {
            return;
        }

        speechStates.put(sourceSessionId, new SpeechState(speechStartedAtNanos, false));
        ContextSample sample = latestAtOrBefore(speechStartedAtNanos);
        DialogueContextFrame frame = sample == null ? DialogueContextFrame.empty("") : sample.frame();
        long frameObservedAtNanos = sample == null ? 0L : sample.observedAtNanos();
        frozenContexts.put(sourceSessionId, new FrozenContext(
                frame.withSpeechStartedAtMillis(speechStartedAtMillis),
                speechStartedAtNanos,
                frameObservedAtNanos,
                sample != null
        ));
        evictOldestIfNeeded();
    }

    /** Closes a turn and records its terminal mark so a delayed start cannot recreate it. */
    public synchronized void finish(long sourceSessionId, long speechEndedAtNanos) {
        if (sourceSessionId <= 0L || speechEndedAtNanos == 0L) {
            return;
        }

        SpeechState previous = speechStates.get(sourceSessionId);
        if (previous != null && (previous.terminal()
                ? !isAfter(speechEndedAtNanos, previous.occurredAtNanos())
                : isAfter(previous.occurredAtNanos(), speechEndedAtNanos))) {
            return;
        }

        speechStates.put(sourceSessionId, new SpeechState(speechEndedAtNanos, true));
        frozenContexts.remove(sourceSessionId);
        evictOldestIfNeeded();
    }

    /** The frame pinned by the newest active speech turn, if one exists. */
    public synchronized Optional<DialogueContextFrame> active() {
        return frozenContexts.values().stream()
                .max((left, right) -> compareNanos(left.speechStartedAtNanos(), right.speechStartedAtNanos()))
                .map(FrozenContext::frame);
    }

    /** Atomically consumes a turn's frozen frame. */
    public synchronized Optional<DialogueContextFrame> consume(long sourceSessionId) {
        if (sourceSessionId <= 0L) {
            return Optional.empty();
        }
        FrozenContext context = frozenContexts.remove(sourceSessionId);
        if (context == null) {
            return Optional.empty();
        }
        speechStates.computeIfPresent(sourceSessionId,
                (sessionId, state) -> new SpeechState(state.occurredAtNanos(), true));
        return Optional.of(context.frame());
    }

    public synchronized void clear() {
        contextHistory.clear();
        speechStates.clear();
        frozenContexts.clear();
    }

    private ContextSample latestAtOrBefore(long timestampNanos) {
        ContextSample latest = null;
        for (ContextSample sample : contextHistory) {
            if (isAfter(sample.observedAtNanos(), timestampNanos)) {
                break;
            }
            latest = sample;
        }
        return latest;
    }

    private void evictOldestIfNeeded() {
        while (speechStates.size() > MAX_ENTRIES) {
            long oldestSessionId = speechStates.entrySet().stream()
                    .min((left, right) -> compareNanos(left.getValue().occurredAtNanos(), right.getValue().occurredAtNanos()))
                    .map(Map.Entry::getKey)
                    .orElseThrow();
            speechStates.remove(oldestSessionId);
            frozenContexts.remove(oldestSessionId);
        }
    }

    private static boolean isWorldExit(DialogueContextFrame frame) {
        return frame.contextSnapshot().availability() == DialogueContextAvailability.WORLD_UNAVAILABLE;
    }

    private static boolean isAfter(long candidateNanos, long referenceNanos) {
        return candidateNanos - referenceNanos > 0L;
    }

    private static int compareNanos(long leftNanos, long rightNanos) {
        return Long.compare(leftNanos - rightNanos, 0L);
    }

    private record ContextSample(DialogueContextFrame frame, long observedAtNanos) {
    }

    private record SpeechState(long occurredAtNanos, boolean terminal) {
    }

    private record FrozenContext(
            DialogueContextFrame frame,
            long speechStartedAtNanos,
            long frameObservedAtNanos,
            boolean hasObservedFrame
    ) {
    }
}
