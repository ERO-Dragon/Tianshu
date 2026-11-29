package com.rheinmetal.tianshu.mc.network;

import com.rheinmetal.tianshu.protocol.payload.WorldEventPayload;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Ordering, splitting and bounds of a tick's facts, without needing a game classpath. */
class GameFactBatchTest {

    @Test
    void factsKeepProductionOrderAndTheirOwnTimestamps() {
        GameFactBatch batch = new GameFactBatch(List.of(
                fact("first", 1_000L),
                fact("second", 1_002L),
                fact("third", 1_001L)
        ));

        List<WorldEventPayload> events = batch.toWorldEvents("player");

        assertTrue(events.stream().allMatch(event -> event.playerId().equals("player")));
        assertEquals(List.of("first", "second", "third"),
                events.stream().map(WorldEventPayload::eventType).toList(),
                "the receiver replays the server's order, it does not re-sort");
        assertEquals(List.of(1_000L, 1_002L, 1_001L),
                events.stream().map(WorldEventPayload::occurredAtMillis).toList(),
                "each fact keeps the time it happened, not the time the batch was sent");
    }

    @Test
    void addressedCustomEventSurvivesTheGameFactsChannel() {
        var event = new WorldEventPayload("maid:stamina", "player", "world",
                Map.of("entityUuid", "npc", "stamina", "10"), 123L);
        var fact = GameFact.fromEvent(event);
        assertEquals(List.of(event), new GameFactBatch(List.of(fact)).toWorldEvents("player"));
    }

    @Test
    void largeEventsSplitAtThePayloadLimitAndRetainTheirOrder() {
        var fields = new java.util.LinkedHashMap<String, String>();
        String text = "木".repeat(30_000);
        for (int i = 0; i < 7; i++) fields.put("key-" + i, text);
        var event = new WorldEventPayload("maid:scan", "player", "world", fields, 1L);
        var fact = GameFact.fromEvent(event);
        var small = fact("tail", 2L);
        var pieces = new GameFactBatch(List.of(fact, fact, small)).split(GameFactBatch.MAX_FACTS);
        assertEquals(List.of(new GameFactBatch(List.of(fact)), new GameFactBatch(List.of(fact, small))), pieces);
        for (int i = 7; i < 12; i++) fields.put("key-" + i, text);
        var oversized = new WorldEventPayload("maid:scan", "player", "world", fields, 1L);
        assertThrows(IllegalArgumentException.class, () -> GameFact.fromEvent(oversized));
    }

    @Test
    void anEmptyBatchProducesNoEvents() {
        assertTrue(new GameFactBatch(List.of()).toWorldEvents("player").isEmpty());
    }

    @Test
    void aBatchLongerThanThePacketLimitIsSplitWithoutChangingOrder() {
        List<GameFact> facts = new ArrayList<>();
        for (int index = 0; index < GameFactBatch.MAX_FACTS + 2; index++) {
            facts.add(fact("fact-" + index, index));
        }

        List<GameFactBatch> pieces = new GameFactBatch(facts).split(GameFactBatch.MAX_FACTS);

        assertEquals(2, pieces.size());
        assertEquals(GameFactBatch.MAX_FACTS, pieces.get(0).facts().size());
        assertEquals(2, pieces.get(1).facts().size());
        assertEquals("fact-0", pieces.get(0).facts().get(0).factId());
        assertEquals("fact-" + GameFactBatch.MAX_FACTS, pieces.get(1).facts().get(0).factId());
    }

    @Test
    void factValuesAreAnImmutableSnapshot() {
        Map<String, String> source = new java.util.HashMap<>();
        source.put("k", "v");
        GameFact fact = new GameFact("id", "minecraft:overworld", 1L, source);
        source.put("k", "changed");

        assertEquals("v", fact.values().get("k"));
        assertThrows(UnsupportedOperationException.class, () -> fact.values().put("other", "x"));
    }

    @Test
    void declaredBoundsAreRejectedBeforeAllocation() {
        assertThrows(IllegalArgumentException.class,
                () -> GameFactLimits.requireFactCount(GameFactBatch.MAX_FACTS + 1));
        assertThrows(IllegalArgumentException.class,
                () -> GameFactLimits.requirePacketBytes(GameFactBatch.MAX_BYTES + 1));
    }

    private static GameFact fact(String factId, long occurredAtMillis) {
        return new GameFact(factId, "minecraft:overworld", occurredAtMillis, Map.of("k", "v"));
    }
}
