package com.rheinmetal.tianshu.presence;

import com.rheinmetal.tianshu.api.assembly.TickSignals;

import com.rheinmetal.tianshu.presence.payload.PresenceReplyPayload;
import com.rheinmetal.tianshu.presence.protocol.PresencePayloadTypes;
import com.rheinmetal.tianshu.presence.protocol.PresenceTopics;
import com.rheinmetal.tianshu.protocol.adapter.AbstractProtocolAdapter;
import com.rheinmetal.tianshu.protocol.adapter.AdapterDefaults;
import com.rheinmetal.tianshu.protocol.runtime.ModuleRuntimeAccess;

/** Optional display outlet. Each publisher chooses its own messages and frozen speaker identities. */
public final class PresenceReplyPublisher extends AbstractProtocolAdapter {
    public PresenceReplyPublisher(ModuleRuntimeAccess runtime, String sourceId) {
        super(sourceId, sourceId, runtime, AdapterDefaults.standard());
    }

    /** A producer-owned stream. Close on interruption, complete with the final full text on success. */
    public Stream stream(PresenceReplyPayload.Message message) {
        return new Stream(message);
    }

    public final class Stream implements AutoCloseable {
        private final PresenceReplyPayload.Message message;
        private final StringBuilder pending = new StringBuilder();
        private TickSignals.Subscription tick;
        private long sequence;
        private int sent;
        private boolean closed;

        private Stream(PresenceReplyPayload.Message message) {
            this.message = message;
        }

        public synchronized void append(String chunk) {
            if (closed || chunk == null || chunk.isEmpty()) return;
            int room = PresenceReplyPayload.TEXT_LIMIT + 1 - sent - pending.length();
            if (room <= 0) return;
            pending.append(chunk, 0, Math.min(room, chunk.length()));
            if (tick == null) tick = TickSignals.subscribe(TickSignals.TICK, ignored -> flush());
        }

        private synchronized void flush() {
            if (closed || pending.isEmpty()) return;
            int end = pending.length();
            if (Character.isHighSurrogate(pending.charAt(end - 1))) end--;
            tick.close();
            tick = null;
            if (end == 0) return;
            String delta = pending.substring(0, end);
            pending.delete(0, end);
            sent += end;
            publish(new PresenceReplyPayload(message, ++sequence, PresenceReplyPayload.Phase.APPEND, delta));
        }

        public synchronized void complete(String fullText) {
            finish(PresenceReplyPayload.Phase.COMPLETE, fullText);
        }

        @Override
        public synchronized void close() {
            finish(PresenceReplyPayload.Phase.CANCEL, "");
        }

        private void finish(PresenceReplyPayload.Phase phase, String text) {
            if (closed) return;
            closed = true;
            if (tick != null) tick.close();
            pending.setLength(0);
            publish(new PresenceReplyPayload(message, ++sequence, phase, text));
        }
    }

    public void publish(PresenceReplyPayload update) {
        if (runtime().topicSubscriberCount(PresenceTopics.REPLY) > 0) {
            publishTopic(PresenceTopics.REPLY, PresencePayloadTypes.REPLY, update);
        }
    }
}
