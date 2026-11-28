package com.rheinmetal.tianshu.api.game;

import com.rheinmetal.tianshu.api.assembly.SignalFailures;
import com.rheinmetal.tianshu.api.tool.ToolSide;
import com.rheinmetal.tianshu.protocol.payload.WorldEventPayload;
import com.rheinmetal.tianshu.protocol.payload.WorldEventTypes;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;

/** Indexed notifications for one world session. Consumers only record the occurrence in this callback. */
public final class WorldEventSession implements AutoCloseable {
    private static final Map<ToolSide, WorldEventSession> ACTIVE = new EnumMap<>(ToolSide.class);
    private record Key(String type, String entity) {}
    private final Map<Key, List<Consumer<WorldEventPayload>>> listeners = new HashMap<>();
    private final ToolSide side;
    private volatile boolean closed;
    private final Function<Consumer<WorldEventPayload>, Runnable> connect;
    private Runnable disconnect;
    private long generation;

    private WorldEventSession(ToolSide side, Function<Consumer<WorldEventPayload>, Runnable> connect) {
        this.connect = connect;
        this.side = side;
    }

    public static synchronized WorldEventSession open(ToolSide side) {
        return open(side, null);
    }

    public static synchronized WorldEventSession open(ToolSide side, Function<Consumer<WorldEventPayload>, Runnable> connect) {
        WorldEventSession previous = ACTIVE.get(side);
        if (previous != null) previous.close();
        WorldEventSession session = new WorldEventSession(side, connect);
        ACTIVE.put(side, session);
        return session;
    }

    public static synchronized WorldEventSession current(ToolSide side) {
        return ACTIVE.get(side);
    }

    public boolean closed() {
        return closed;
    }

    public synchronized boolean hasSubscribers() {
        return !listeners.isEmpty();
    }

    public synchronized Runnable subscribe(String type, String entity, Consumer<WorldEventPayload> listener) {
        Objects.requireNonNull(listener);
        Key key = new Key(Objects.requireNonNull(type), Objects.requireNonNull(entity));
        if (closed) {
            throw new IllegalStateException("world event session ended");
        }
        if (listeners.isEmpty() && connect != null) {
            long token = ++generation;
            disconnect = connect.apply(event -> deliver(event, token));
        }
        // Each release belongs to one registration, even if the same consumer subscribes again.
        Consumer<WorldEventPayload> registration = listener::accept;
        listeners.computeIfAbsent(key, ignored -> new ArrayList<>()).add(registration);
        return () -> remove(key, registration);
    }

    private synchronized void remove(Key key, Consumer<WorldEventPayload> listener) {
        var bucket = listeners.get(key);
        if (bucket != null && bucket.remove(listener) && bucket.isEmpty()) {
            listeners.remove(key);
            if (listeners.isEmpty()) disconnect();
        }
    }

    public void publish(WorldEventPayload event) {
        deliver(event, -1);
    }

    private void deliver(WorldEventPayload event, long token) {
        List<Consumer<WorldEventPayload>> recipients;
        synchronized (this) {
            if (listeners.isEmpty() || (token >= 0 && token != generation)) return;
            var bucket = listeners.get(new Key(event.eventType(), event.values().getOrDefault(WorldEventTypes.VALUE_ENTITY_UUID, event.playerId())));
            if (bucket == null) return;
            recipients = List.copyOf(bucket);
        }
        for (var listener : recipients) {
            try {
                listener.accept(event);
            } catch (RuntimeException failure) {
                SignalFailures.report("world-events", event.eventType(), failure);
            }
        }
    }

    private void disconnect() {
        generation++;
        if (disconnect != null) {
            disconnect.run();
            disconnect = null;
        }
    }

    @Override
    public void close() {
        synchronized (WorldEventSession.class) {
            ACTIVE.remove(side, this);
            synchronized (this) {
                closed = true;
                listeners.clear();
                disconnect();
            }
        }
    }
}
