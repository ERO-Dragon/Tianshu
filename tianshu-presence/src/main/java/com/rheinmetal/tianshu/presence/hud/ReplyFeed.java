package com.rheinmetal.tianshu.presence.hud;

import com.rheinmetal.tianshu.presence.payload.PresenceReplyPayload;
import com.rheinmetal.tianshu.presence.payload.PresenceReplyPayload.Message;
import com.rheinmetal.tianshu.presence.payload.PresenceReplyPayload.Phase;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Iterator;
import java.util.List;

/** Immutable render snapshots. Protocol callbacks never use the surface. */
public final class ReplyFeed {
    static final long FADE_MS = 320;
    static final long STREAM_TIMEOUT_MS = 30_000;
    record Key(String source, String turn, String id, PresenceReplyPayload.Role role) {}
    record Entry(Key key, Message message, String text, long sequence, boolean complete, boolean streamed,
                 long receivedAt, long updatedAt) {}

    private final LinkedHashSet<Key> retired = new LinkedHashSet<>();
    private final LinkedHashMap<Key, Entry> active = new LinkedHashMap<>();
    private List<Entry> snapshot = List.of();
    private long nextExpiry = Long.MAX_VALUE;
    private long lastHold = -1;
    private long openedAt = Long.MAX_VALUE;

    public synchronized void open(long now) {
        close();
        openedAt = now;
    }

    public synchronized void resetWorld(long now) {
        if (openedAt != Long.MAX_VALUE) open(now);
    }

    public synchronized void close() {
        active.clear();
        snapshot = List.of();
        nextExpiry = Long.MAX_VALUE;
        retired.clear();
        openedAt = Long.MAX_VALUE;
    }

    public synchronized void accept(String source, PresenceReplyPayload update, long now) {
        Message message = update.message();
        if (message.startedAt() < openedAt || message.startedAt() > now) return;
        Key key = new Key(source, message.turnId(), message.messageId(), message.role());
        if (retired.contains(key)) return;
        Entry previous = active.get(key);
        if (previous != null && (previous.complete || previous.sequence >= update.sequence())) return;
        boolean complete = update.phase() == Phase.COMPLETE;
        if (update.phase() == Phase.CANCEL || complete && update.text().isBlank()) {
            active.remove(key);
            retire(key);
        } else {
            String text = update.text();
            if (!complete && previous != null) {
                text = PresenceReplyPayload.limit(previous.text + text, PresenceReplyPayload.TEXT_LIMIT);
            }
            if (text.isEmpty()) return;
            Entry entry = new Entry(key, previous == null ? message : previous.message, text, update.sequence(), complete,
                    !complete || previous != null && previous.streamed, previous == null ? now : previous.receivedAt, now);
            active.put(key, entry);
            nextExpiry = Math.min(nextExpiry, expiresAt(entry, lastHold));
        }
        snapshot = null;
    }

    synchronized List<Entry> visible(long now, long hold) {
        expire(now, hold);
        if (snapshot == null) snapshot = List.copyOf(active.values());
        return snapshot;
    }

    public synchronized void expire(long now, long hold) {
        if (hold == lastHold && now < nextExpiry) return;
        lastHold = hold;
        nextExpiry = Long.MAX_VALUE;
        for (Iterator<Entry> it = active.values().iterator(); it.hasNext();) {
            Entry entry = it.next();
            long deadline = expiresAt(entry, hold);
            if (now >= deadline) {
                retire(entry.key);
                it.remove();
                snapshot = null;
            } else {
                nextExpiry = Math.min(nextExpiry, deadline);
            }
        }
    }

    private static long expiresAt(Entry entry, long hold) {
        return entry.updatedAt + (entry.complete ? hold + FADE_MS : STREAM_TIMEOUT_MS);
    }

    private void retire(Key key) {
        retired.add(key);
        if (retired.size() > 128) {
            Iterator<Key> iterator = retired.iterator();
            iterator.next();
            iterator.remove();
        }
    }
}
