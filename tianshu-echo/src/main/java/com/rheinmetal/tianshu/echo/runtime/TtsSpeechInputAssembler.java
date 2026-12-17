package com.rheinmetal.tianshu.echo.runtime;

import com.rheinmetal.tianshu.echo.text.TtsStreamBuffer;
import com.rheinmetal.tianshu.echo.text.TtsTextNormalizer;
import com.rheinmetal.tianshu.echo.contract.TtsTextInputMode;
import com.rheinmetal.tianshu.text.SentenceSegmenter;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.LongSupplier;

/**
 * Turns the packets of one speech session into whole sentences, and owns what that session lost.
 *
 * <p>A stream is many packets and one lifetime: this is the only component that knows when a stream opens,
 * ends, is cancelled or is reclaimed as idle. The runtime's script bookkeeping therefore lives here — per
 * {@link StreamState}, not per packet and not in a second map the runtime would have to clear at every
 * abort path. A cancelled stream takes its record with it; only the runtime's own end/close calls report.</p>
 */
public final class TtsSpeechInputAssembler {
    private final Map<TtsSpeechSessionKey, StreamState> streams = new HashMap<>();
    private final Map<TtsSpeechSessionRef, StreamState> states = new HashMap<>();
    private final LongSupplier clock;
    private long generationSequence;

    public TtsSpeechInputAssembler() {
        this(System::currentTimeMillis);
    }

    TtsSpeechInputAssembler(LongSupplier clock) {
        this.clock = clock == null ? System::currentTimeMillis : clock;
    }

    public synchronized Batch accept(
            TtsSpeechSessionKey key,
            TtsTextInputMode inputMode,
            String text,
            boolean end
    ) {
        if (key == null) {
            throw new IllegalArgumentException("TTS speech session key is required");
        }
        TtsTextInputMode mode = inputMode == null ? TtsTextInputMode.DOCUMENT : inputMode;
        if (mode == TtsTextInputMode.DOCUMENT) {
            TtsSpeechSessionRef ref = nextRef(key);
            return document(ref, text);
        }

        StreamState state = streams.get(key);
        if (state != null && state.ending) {
            // A packet after end belongs to a new generation. Keep the old record available to the runtime
            // until its end handler calls finish(ref).
            streams.remove(key, state);
            state = null;
        }
        boolean opened = state == null;
        if (state == null) {
            state = new StreamState(mode, nextRef(key));
            streams.put(key, state);
            states.put(state.ref, state);
        } else if (state.mode != mode) {
            throw new IllegalArgumentException("TTS speech input mode cannot change within a session");
        }
        state.lastPacketMillis = clock.getAsLong();

        List<String> sentences = new ArrayList<>();
        String normalized = normalize(text);
        if (mode == TtsTextInputMode.SENTENCE_STREAM) {
            if (!normalized.isBlank()) {
                sentences.add(normalized);
            }
        } else {
            sentences.addAll(state.buffer.appendSegments(text));
        }
        if (end) {
            if (mode == TtsTextInputMode.RAW_TEXT_STREAM) {
                state.buffer.flush().ifPresent(sentences::add);
            }
            // Keep the stream record until the runtime has read what it lost and called finish: the count
            // belongs to the whole stream, and this batch is the stream's last chance to report it.
            state.ending = true;
        }
        return new Batch(opened, List.copyOf(sentences), end, state.ref);
    }

    public synchronized void cancel(TtsSpeechSessionRef ref) {
        removeCurrent(ref);
    }

    /**
     * Records how much of one packet the loaded model could not say.
     *
     * <p>The stream keeps the total: an English stream arrives as many packets, and each of them may look
     * empty on its own. The assembler owns the stream's lifetime, so the bookkeeping cannot outlive it and
     * a cancelled stream takes its record with it.</p>
     */
    public synchronized void noteScriptLoss(
            TtsSpeechSessionRef ref,
            Map<TtsTextNormalizer.Script, Integer> removedCharacters,
            boolean spoke
    ) {
        StreamState state = current(ref);
        if (state == null) {
            return;
        }
        if (removedCharacters != null) {
            removedCharacters.forEach((script, count) ->
                    state.removedCharacters.merge(script, Math.max(0, count), Integer::sum));
        }
        state.spoke |= spoke;
    }

    /** What this open stream has lost to the model's script coverage so far. */
    public synchronized ScriptLoss scriptLoss(TtsSpeechSessionRef ref) {
        StreamState state = current(ref);
        return state == null ? ScriptLoss.NONE : new ScriptLoss(state.removedCharacters, state.spoke);
    }

    /** Drops the stream record after the runtime has read its last batch. */
    public synchronized void finish(TtsSpeechSessionRef ref) {
        removeCurrent(ref);
    }

    public synchronized boolean isOpen(TtsSpeechSessionRef ref) {
        StreamState state = current(ref);
        return state != null && !state.ending;
    }

    /** Every stream that can still take text, so a stop can leave a barrier for it. */
    public synchronized java.util.Set<TtsSpeechSessionRef> openRefs() {
        java.util.Set<TtsSpeechSessionRef> open = new java.util.LinkedHashSet<>();
        for (StreamState state : streams.values()) {
            if (!state.ending) {
                open.add(state.ref);
            }
        }
        return java.util.Set.copyOf(open);
    }

    /**
     * Marks a stream ended the way its own end packet would, returning whatever text it still held. The
     * record stays until the runtime calls {@link #finish}: the flushed tail still has to be counted.
     */
    public synchronized Batch endStream(TtsSpeechSessionRef ref) {
        StreamState state = current(ref);
        if (state == null) {
            return new Batch(false, List.of(), true, ref);
        }
        return endStream(state);
    }

    /** Ends the stream only if its last packet is still older than the idle threshold. */
    public synchronized Optional<Batch> endIfIdle(TtsSpeechSessionRef ref, long now, long idleMillis) {
        StreamState state = current(ref);
        if (state == null || state.ending || streams.get(ref.key()) != state
                || now - state.lastPacketMillis < idleMillis) {
            return Optional.empty();
        }
        return Optional.of(endStream(state));
    }

    private Batch endStream(StreamState state) {
        Optional<String> tail = state.buffer.flush();
        state.ending = true;
        return new Batch(false, tail.map(List::of).orElse(List.of()), true, state.ref);
    }

    /**
     * The open streams that have received no packet for at least {@code idleMillis}.
     *
     * <p>The stream's own record of when it last heard from its caller belongs here, where the stream lives:
     * a caller that died mid-stream is a property of the stream, not of the runtime. Reporting instead of
     * closing keeps the decision (flush the tail, complete the session) in the runtime.</p>
     */
    public synchronized List<TtsSpeechSessionRef> idleRefs(long now, long idleMillis) {
        List<TtsSpeechSessionRef> idle = new ArrayList<>();
        for (StreamState state : streams.values()) {
            if (state.ending) {
                continue;
            }
            if (now - state.lastPacketMillis >= idleMillis) {
                idle.add(state.ref);
            }
        }
        return List.copyOf(idle);
    }

    public synchronized void clear() {
        states.values().forEach(state -> state.buffer.clear());
        streams.clear();
        states.clear();
    }

    private Batch document(TtsSpeechSessionRef ref, String text) {
        TtsStreamBuffer buffer = new TtsStreamBuffer(SentenceSegmenter.spokenDialogue());
        List<String> sentences = new ArrayList<>(buffer.appendSegments(text));
        buffer.flush().ifPresent(sentences::add);
        return new Batch(true, List.copyOf(sentences), true, ref);
    }

    private TtsSpeechSessionRef nextRef(TtsSpeechSessionKey key) {
        generationSequence = Math.incrementExact(generationSequence);
        return new TtsSpeechSessionRef(key, generationSequence);
    }

    private StreamState current(TtsSpeechSessionRef ref) {
        return ref == null ? null : states.get(ref);
    }

    private void removeCurrent(TtsSpeechSessionRef ref) {
        StreamState state = current(ref);
        if (state == null) {
            return;
        }
        states.remove(ref, state);
        streams.remove(ref.key(), state);
        state.buffer.clear();
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim();
    }

    public record Batch(boolean opened, List<String> sentences, boolean ended, TtsSpeechSessionRef ref) {
        public Batch {
            sentences = sentences == null ? List.of() : List.copyOf(sentences);
        }
    }

    /**
     * What an open stream has lost to the loaded model's script coverage: how many characters were dropped per
     * writing system, and whether the stream ever produced a sentence the model could say.
     */
    public record ScriptLoss(Map<TtsTextNormalizer.Script, Integer> removedCharacters, boolean spoke) {
        public static final ScriptLoss NONE = new ScriptLoss(Map.of(), false);

        public ScriptLoss {
            removedCharacters = removedCharacters == null ? Map.of() : Map.copyOf(removedCharacters);
        }

        public int totalRemovedCharacters() {
            return removedCharacters.values().stream().mapToInt(Integer::intValue).sum();
        }

        /** A stream that never said a word and had text dropped to nothing is worth exactly one report. */
        public boolean silent() {
            return !spoke && totalRemovedCharacters() > 0;
        }
    }

    private static final class StreamState {
        private final TtsTextInputMode mode;
        private final TtsSpeechSessionRef ref;
        private final TtsStreamBuffer buffer = new TtsStreamBuffer(SentenceSegmenter.spokenDialogue());
        /** When the last packet of this stream arrived; the only thing that keeps it alive. */
        private long lastPacketMillis;
        /** What the stream lost to script coverage, accumulated over its packets. */
        private final Map<TtsTextNormalizer.Script, Integer> removedCharacters =
                new java.util.EnumMap<>(TtsTextNormalizer.Script.class);
        private boolean spoke;
        /** The end packet arrived; the record waits for the runtime to read it and call {@link #finish}. */
        private boolean ending;

        private StreamState(TtsTextInputMode mode, TtsSpeechSessionRef ref) {
            this.mode = mode;
            this.ref = ref;
        }
    }
}
