package com.rheinmetal.tianshu.mc.network;

import com.rheinmetal.tianshu.api.game.WorldEventSession;
import com.rheinmetal.tianshu.api.tool.ToolSide;
import com.rheinmetal.tianshu.protocol.payload.WorldEventPayload;

import java.util.Map;

/**
 * One authoritative fact inside a {@link GameFactBatchPacket}.
 *
 * <p>The wire type is a platform concern and lives here, not in the protocol api: the receiving side turns it
 * straight into a {@link WorldEventPayload}, which is the shape every consumer already understands. A fact that no
 * client knows how to consume is dropped there — the client is allowed to be older than the server.</p>
 */
public record GameFact(
        String factId,
        String dimensionId,
        long occurredAtMillis,
        Map<String, String> values
) {
    public GameFact {
        factId = factId == null ? "" : factId.trim();
        dimensionId = dimensionId == null ? "" : dimensionId.trim();
        values = values == null ? Map.of() : Map.copyOf(values);
    }

    public static GameFact fromEvent(WorldEventPayload event) {
        var fact = new GameFact(event.eventType(), event.dimensionId(), event.occurredAtMillis(), event.values());
        fact.packetBytes();
        return fact;
    }

    /** Upper bound for grouping small facts. Measure large facts before rejecting a valid payload. */
    int packetBytes() {
        GameFactLimits.requireValueCount(values.size());
        int bytes = wireBytes(false);
        if (bytes > GameFactBatch.MAX_FACT_BYTES) {
            bytes = wireBytes(true);
            if (bytes > GameFactBatch.MAX_FACT_BYTES) {
                throw new IllegalArgumentException("world event exceeds the clientbound packet limit");
            }
        }
        return bytes;
    }

    private int wireBytes(boolean measureUtf8) {
        int bytes = Long.BYTES + 1 + textBytes(factId, measureUtf8) + textBytes(dimensionId, measureUtf8);
        for (var field : values.entrySet()) {
            bytes += textBytes(field.getKey(), measureUtf8) + textBytes(field.getValue(), measureUtf8);
        }
        return bytes;
    }

    private static int textBytes(String text, boolean measureUtf8) {
        GameFactLimits.requireText(text, "text");
        int length = measureUtf8 ? text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length : 3 * text.length();
        int prefix = length < 128 ? 1 : length < 16_384 ? 2 : 3;
        return prefix + length;
    }

    /** Authoritative in-process observers are independent of the player's optional network channel. */
    public void notifyServer(String player) {
        var session = WorldEventSession.current(ToolSide.SERVER);
        if (session != null && session.hasSubscribers()) {
            session.publish(toWorldEvent(player));
        }
    }

    /** The protocol shape every consumer already reads; no client-side class is touched here. */
    public WorldEventPayload toWorldEvent(String playerId) {
        return new WorldEventPayload(factId, playerId, dimensionId, values, occurredAtMillis);
    }
}
