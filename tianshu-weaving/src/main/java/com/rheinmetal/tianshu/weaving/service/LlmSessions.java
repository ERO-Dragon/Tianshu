package com.rheinmetal.tianshu.weaving.service;

import com.rheinmetal.tianshu.weaving.contract.LLMPromptRequestPayload.MessageItemPayload;
import com.rheinmetal.tianshu.weaving.contract.LLMSessionPayload;
import com.rheinmetal.tianshu.weaving.contract.LLMToolSpecPayload;
import com.rheinmetal.tianshu.weaving.contract.LLMSessionResultPayload.PromptMeasurement;
import com.rheinmetal.tianshu.weaving.contract.LLMSessionResultPayload;

import com.rheinmetal.tianshu.weaving.settings.WeavingConfiguration;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.nio.file.Path;
import java.util.function.LongSupplier;

/** Owned by one generation service. Only committed turns are visible to readers. */
public final class LlmSessions {
    private final long idleNanos;
    private final int capacity;
    private final LongSupplier clock;

    private final Path archiveRoot;
    private final int recordLimit;

    LlmSessions(int capacity, int idleMinutes, LongSupplier clock, Path archiveRoot) {
        this(capacity, idleMinutes, clock, archiveRoot, WeavingConfiguration.DEFAULT_SESSION_TURN_LIMIT_BYTES);
    }

    LlmSessions(int capacity, int idleMinutes, LongSupplier clock, Path archiveRoot, int recordLimit) {
        this.recordLimit = recordLimit;
        this.archiveRoot = archiveRoot;
        this.capacity = capacity;
        this.idleNanos = java.util.concurrent.TimeUnit.MINUTES.toNanos(idleMinutes);
        this.clock = clock;
    }

    private final java.util.Set<String> deleting = new java.util.HashSet<>();
    private final Map<String, Session> entries = new HashMap<>();

    private static final class Session {
        final LlmSessionArchive archive;
        List<LLMToolSpecPayload> tools;
        List<MessageItemPayload> history;
        long journalBytes;
        PromptMeasurement lastRequest;
        long touched;
        boolean busy;

        Session(LlmSessionArchive archive, List<MessageItemPayload> initial, List<LLMToolSpecPayload> tools, long now) {
            this.touched = now;
            this.archive = archive;
            this.tools = tools;
            this.history = initial;
        }
    }

    LLMSessionResultPayload manage(String owner, LLMSessionPayload request) {
        if (owner == null || owner.isBlank() || request.action() == null) {
            throw rejected("LLM_INVALID_SESSION_REQUEST");
        }
        String id = request.sessionId();
        if (request.action() == LLMSessionPayload.Action.LIST) {
            return new LLMSessionResultPayload(null, List.of(), null, null, LlmSessionArchive.list(archiveRoot, owner));
        }
        if (request.action() == LLMSessionPayload.Action.DELETE) {
            return delete(owner, id);
        }
        if (request.action() == LLMSessionPayload.Action.CREATE) {
            var initial = request.systemPrompt() == null || request.systemPrompt().isEmpty()
                    ? List.<MessageItemPayload>of() : List.of(MessageItemPayload.system(request.systemPrompt()));
            LlmSessionArchive archive = LlmSessionArchive.create(archiveRoot, owner);
            id = archive.id().toString();
            Session session = new Session(archive, initial, request.tools(), clock.getAsLong());
            synchronized (this) {
                expireIdle();
                if (entries.size() >= capacity) {
                    throw rejected("LLM_SESSION_LIMIT");
                }
                session.busy = true;
                entries.put(id, session);
            }
            try {
                archive.save(initial, session.tools, recordLimit);
            } catch (RuntimeException failure) {
                synchronized (this) {
                    entries.remove(id);
                }
                throw failure;
            }
            synchronized (this) {
                session.busy = false;
                session.touched = clock.getAsLong();
            }
            return new LLMSessionResultPayload(id, initial, null);
        }
        if (request.action() == LLMSessionPayload.Action.READ) {
            return new LLMSessionResultPayload(id, read(owner, id).messages(), null);
        }
        if (request.action() == LLMSessionPayload.Action.STATUS) {
            throw rejected("LLM_INVALID_SESSION_REQUEST");
        }
        synchronized (this) {
            expireIdle();
            if (entries.containsKey(id) || request.action() == LLMSessionPayload.Action.CLOSE) {
                Session session = owned(owner, id);
                if (request.action() == LLMSessionPayload.Action.CLOSE) {
                    requireIdle(session);
                    entries.remove(id);
                    return new LLMSessionResultPayload(id, List.of(), null);
                }
                return new LLMSessionResultPayload(id, session.history, null);
            }
        }
        return resume(LlmSessionArchive.locate(archiveRoot, owner, id));
    }

    LlmSessionArchive.Loaded read(String owner, String id) {
        if (owner == null || owner.isBlank()) {
            throw rejected("LLM_INVALID_SESSION_REQUEST");
        }
        synchronized (this) {
            expireIdle();
            if (entries.containsKey(id)) {
                var session = owned(owner, id);
                return new LlmSessionArchive.Loaded(session.history, session.tools, session.journalBytes, session.lastRequest);
            }
        }
        return LlmSessionArchive.locate(archiveRoot, owner, id).load();
    }

    private LLMSessionResultPayload delete(String owner, String id) {
        var archive = LlmSessionArchive.locate(archiveRoot, owner, id, true);
        String key = archive.id().toString();
        synchronized (this) {
            if (entries.containsKey(key)) {
                requireIdle(owned(owner, key));
            }
            if (!deleting.add(key)) {
                throw rejected("LLM_SESSION_BUSY");
            }
            entries.remove(key);
        }
        try {
            archive.delete();
            return new LLMSessionResultPayload(key, List.of(), null);
        } finally {
            synchronized (this) {
                deleting.remove(key);
            }
        }
    }

    private LLMSessionResultPayload resume(LlmSessionArchive archive) {
        String id = archive.id().toString();
        Session loading;
        synchronized (this) {
            expireIdle();
            if (deleting.contains(id)) {
                throw rejected("LLM_SESSION_BUSY");
            }
            if (entries.containsKey(id)) {
                return new LLMSessionResultPayload(id, owned(archive.owner(), id).history, null);
            }
            if (entries.size() >= capacity) {
                throw rejected("LLM_SESSION_LIMIT");
            }
            loading = new Session(archive, null, List.of(), clock.getAsLong());
            loading.busy = true;
            entries.put(id, loading);
        }
        // Reserve just this id while reading, so another session can still make progress.
        try {
            var snapshot = archive.load();
            synchronized (this) {
                loading.journalBytes = snapshot.journalBytes();
                loading.history = snapshot.messages();
                loading.lastRequest = snapshot.lastRequest();
                loading.tools = snapshot.tools();
                loading.touched = clock.getAsLong();
                loading.busy = false;
            }
            return new LLMSessionResultPayload(id, snapshot.messages(), null);
        } catch (RuntimeException failure) {
            synchronized (this) {
                entries.remove(id, loading);
            }
            throw failure;
        }
    }

    public synchronized Turn begin(String owner, String id, List<MessageItemPayload> additions) {
        expireIdle();
        Session session = owned(owner, id);
        requireIdle(session);
        if (additions.isEmpty()) {
            throw rejected("LLM_EMPTY_MESSAGES");
        }
        List<MessageItemPayload> messages = new ArrayList<>(session.history);
        messages.addAll(additions);
        Turn turn = new Turn(session, messages);
        session.busy = true;
        return turn;
    }

    private void expireIdle() {
        long now = clock.getAsLong();
        entries.values().removeIf(s -> !s.busy && now - s.touched >= idleNanos);
    }

    private Session owned(String owner, String id) {
        Session session = entries.get(id);
        if (session == null || !session.archive.owner().equals(owner)) {
            throw rejected("LLM_SESSION_NOT_FOUND");
        }
        if (session.history == null) {
            throw rejected("LLM_SESSION_BUSY");
        }
        session.touched = clock.getAsLong();
        return session;
    }

    private static void requireIdle(Session session) {
        if (session.busy) {
            throw rejected("LLM_SESSION_BUSY");
        }
    }

    private static LlmRequestRejectedException rejected(String code) {
        return new LlmRequestRejectedException(code, code);
    }

    public final class Turn implements AutoCloseable {
        private final Session session;
        private final List<MessageItemPayload> messages;
        private boolean released;

        private Turn(Session session, List<MessageItemPayload> messages) {
            this.session = session;
            this.messages = List.copyOf(messages);
        }

        public List<LLMToolSpecPayload> tools() {
            return session.tools;
        }

        public List<MessageItemPayload> messages() {
            return messages;
        }

        public synchronized void commit(MessageItemPayload assistant, PromptMeasurement measurement) {
            if (released) {
                throw new IllegalStateException("LLM_SESSION_TURN_CLOSED");
            }
            List<MessageItemPayload> next = new ArrayList<>(messages);
            next.add(assistant);
            var committed = List.copyOf(next);
            int start = session.history.size();
            long offset = session.archive.append(session.journalBytes, start, committed.subList(start, committed.size()), measurement, recordLimit);
            synchronized (LlmSessions.this) {
                session.journalBytes = offset;
                session.history = committed;
                session.lastRequest = measurement;
                close();
            }
        }

        @Override
        public synchronized void close() {
            synchronized (LlmSessions.this) {
                if (!released) {
                    released = true;
                    session.busy = false;
                    session.touched = clock.getAsLong();
                }
            }
        }
    }
}
