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
            return document(text);
        }

        StreamState state = streams.get(key);
        if (state != null && state.ending) {
            // The runtime reported the last batch but has not cleared the stream yet. A packet that arrives
            // now belongs to a new stream: the old one is over and its record has already been read.
            streams.remove(key);
            state = null;
        }
        boolean opened = state == null;
        if (state == null) {
            state = new StreamState(mode);
            streams.put(key, state);
        } else if (state.mode != mode) {
            throw new IllegalArgumentException("TTS speech input mode cannot change within a session");
        }
        state.lastPacketMillis = System.currentTimeMillis();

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
        return new Batch(opened, List.copyOf(sentences), end);
    }

    public synchronized void cancel(TtsSpeechSessionKey key) {
        StreamState removed = streams.remove(key);
        if (removed != null) {
            removed.buffer.clear();
        }
    }

    /**
     * Records how much of one packet the loaded model could not say.
     *
     * <p>The stream keeps the total: an English stream arrives as many packets, and each of them may look
     * empty on its own. The assembler owns the stream's lifetime, so the bookkeeping cannot outlive it and
     * a cancelled stream takes its record with it.</p>
     */
    public synchronized void noteScriptLoss(
            TtsSpeechSessionKey key,
            Map<TtsTextNormalizer.Script, Integer> removedCharacters,
            boolean spoke
    ) {
        StreamState state = key == null ? null : streams.get(key);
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
    public synchronized ScriptLoss scriptLoss(TtsSpeechSessionKey key) {
        StreamState state = key == null ? null : streams.get(key);
        return state == null ? ScriptLoss.NONE : new ScriptLoss(state.removedCharacters, state.spoke);
    }

    /** Drops the stream record after the runtime has read its last batch. */
    public synchronized void finish(TtsSpeechSessionKey key) {
        streams.remove(key);
    }

    public synchronized boolean isOpen(TtsSpeechSessionKey key) {
        StreamState state = key == null ? null : streams.get(key);
        return state != null && !state.ending;
    }

    /** Every stream that can still take text, so a stop can leave a barrier for it. */
    public synchronized java.util.Set<TtsSpeechSessionKey> openKeys() {
        java.util.Set<TtsSpeechSessionKey> open = new java.util.LinkedHashSet<>();
        for (Map.Entry<TtsSpeechSessionKey, StreamState> entry : streams.entrySet()) {
            if (!entry.getValue().ending) {
                open.add(entry.getKey());
            }
        }
        return java.util.Set.copyOf(open);
    }

    /**
     * Marks a stream ended the way its own end packet would, returning whatever text it still held. The
     * record stays until the runtime calls {@link #finish}: the flushed tail still has to be counted.
     */
    public synchronized Batch endStream(TtsSpeechSessionKey key) {
        StreamState state = key == null ? null : streams.get(key);
        if (state == null) {
            return new Batch(false, List.of(), true);
        }
        Optional<String> tail = state.buffer.flush();
        state.ending = true;
        return new Batch(false, tail.map(List::of).orElse(List.of()), true);
    }

    /**
     * The open streams that have received no packet for at least {@code idleMillis}.
     *
     * <p>The stream's own record of when it last heard from its caller belongs here, where the stream lives:
     * a caller that died mid-stream is a property of the stream, not of the runtime. Reporting instead of
     * closing keeps the decision (flush the tail, complete the session) in the runtime.</p>
     */
    public synchronized List<TtsSpeechSessionKey> idleKeys(long now, long idleMillis) {
        List<TtsSpeechSessionKey> idle = new ArrayList<>();
        for (Map.Entry<TtsSpeechSessionKey, StreamState> entry : streams.entrySet()) {
            if (entry.getValue().ending) {
                continue;
            }
            if (now - entry.getValue().lastPacketMillis >= idleMillis) {
                idle.add(entry.getKey());
            }
        }
        return List.copyOf(idle);
    }

    public synchronized void clear() {
        streams.values().forEach(state -> state.buffer.clear());
        streams.clear();
    }

    private Batch document(String text) {
        TtsStreamBuffer buffer = new TtsStreamBuffer(SentenceSegmenter.spokenDialogue());
        List<String> sentences = new ArrayList<>(buffer.appendSegments(text));
        buffer.flush().ifPresent(sentences::add);
        return new Batch(true, List.copyOf(sentences), true);
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim();
    }

    public record Batch(boolean opened, List<String> sentences, boolean ended) {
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
        private final TtsStreamBuffer buffer = new TtsStreamBuffer(SentenceSegmenter.spokenDialogue());
        /** When the last packet of this stream arrived; the only thing that keeps it alive. */
        private long lastPacketMillis = System.currentTimeMillis();
        /** What the stream lost to script coverage, accumulated over its packets. */
        private final Map<TtsTextNormalizer.Script, Integer> removedCharacters =
                new java.util.EnumMap<>(TtsTextNormalizer.Script.class);
        private boolean spoke;
        /** The end packet arrived; the record waits for the runtime to read it and call {@link #finish}. */
        private boolean ending;

        private StreamState(TtsTextInputMode mode) {
            this.mode = mode;
        }
    }
}
