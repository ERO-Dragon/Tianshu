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
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;

/** Indexed notifications for one world session. Consumers only record the occurrence in this callback. */
public final class WorldEventSession implements AutoCloseable {
    private static final Map<ToolSide, WorldEventSession> ACTIVE = new EnumMap<>(ToolSide.class);
    private record Listener(Consumer<WorldEventPayload> receive, Runnable unloaded) {}
    private final Map<String, Map<String, List<Listener>>> listeners = new HashMap<>();
    private final ToolSide side;
    private volatile boolean closed;
    private final Function<Consumer<WorldEventPayload>, Runnable> connect;
    private volatile BiConsumer<UUID, WorldEventPayload> forward;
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

    /** The server can send a player-addressed occurrence on the optional game facts channel. */
    public static synchronized WorldEventSession openServer(BiConsumer<UUID, WorldEventPayload> forward) {
        Objects.requireNonNull(forward);
        var session = open(ToolSide.SERVER);
        session.forward = forward;
        return session;
    }

    /** Publish on this server and notify the player identified by event.playerId(). */
    public void publishToPlayer(WorldEventPayload event) {
        var transport = forward;
        if (closed) return;
        if (transport == null) throw new IllegalStateException("no server event transport");
        transport.accept(UUID.fromString(event.playerId()), event);
        publish(event);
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

    public Runnable subscribe(String type, String entity, Consumer<WorldEventPayload> listener) {
        return subscribe(type, entity, listener, () -> {});
    }

    public synchronized Runnable subscribe(String type, String entity, Consumer<WorldEventPayload> listener,
                                           Runnable unloaded) {
        Objects.requireNonNull(type);
        Objects.requireNonNull(entity);
        var subscription = new Listener(Objects.requireNonNull(listener), Objects.requireNonNull(unloaded));
        if (closed) throw new IllegalStateException("world event session ended");
        if (listeners.isEmpty() && connect != null) {
            long token = ++generation;
            disconnect = connect.apply(event -> deliver(event, token));
        }
        var types = listeners.computeIfAbsent(entity, ignored -> new HashMap<>());
        var bucket = types.computeIfAbsent(type, ignored -> new ArrayList<>());
        bucket.add(subscription);
        return () -> remove(type, entity, subscription);
    }

    private synchronized void remove(String type, String entity, Listener subscription) {
        var types = listeners.get(entity);
        if (types == null) return;
        var bucket = types.get(type);
        if (bucket == null || !bucket.removeIf(current -> current == subscription) || !bucket.isEmpty()) return;
        types.remove(type);
        if (types.isEmpty()) listeners.remove(entity);
        if (listeners.isEmpty()) disconnect();
    }

    /** Forget only subscriptions belonging to the departing entity in this world. */
    public void entityUnloaded(String entity) {
        Map<String, List<Listener>> removed;
        synchronized (this) {
            removed = listeners.remove(entity);
            if (removed == null) return;
            if (listeners.isEmpty()) disconnect();
        }
        removed.forEach((type, bucket) -> bucket.forEach(listener -> {
            try {
                listener.unloaded().run();
            } catch (RuntimeException failure) {
                SignalFailures.report("world-events", type, failure);
            }
        }));
    }

    public void publish(WorldEventPayload event) {
        deliver(event, -1);
    }

    private void deliver(WorldEventPayload event, long token) {
        List<Listener> recipients;
        synchronized (this) {
            if (listeners.isEmpty() || (token >= 0 && token != generation)) return;
            var types = listeners.get(event.values().getOrDefault(WorldEventTypes.VALUE_ENTITY_UUID, event.playerId()));
            if (types == null) return;
            var bucket = types.get(event.eventType());
            if (bucket == null) return;
            recipients = List.copyOf(bucket);
        }
        for (var listener : recipients) {
            try {
                listener.receive().accept(event);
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
                forward = null;
                listeners.clear();
                disconnect();
            }
        }
    }
}
