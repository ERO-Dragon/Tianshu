package com.rheinmetal.tianshu.dubhe.module.memory;

import com.rheinmetal.tianshu.dubhe.module.recentdialogue.DubheRawTurn;
import com.rheinmetal.tianshu.dubhe.shared.scope.DubheScope;
import com.rheinmetal.tianshu.dubhe.shared.scope.DubheScopeKind;
import com.rheinmetal.tianshu.presence.payload.PresenceWorldEventPayload;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A chat line reaches history as an event, which is what the merged presence payload makes possible.
 *
 * <p>The earlier shape carried chat as its own payload; the module then had two input kinds to keep in step.
 * Now the event type says "someone spoke" and these checks pin the projection: the speaker is preserved, the
 * words are preserved, and two people saying the same thing stay two lines.</p>
 */
class DubhePresenceChatMessageMapperTest {

    private static final DubheScope SCOPE =
            new DubheScope("player", "world", "World", DubheScopeKind.LOCAL_WORLD, true);

    private final DubhePresenceChatMessageMapper mapper = new DubhePresenceChatMessageMapper();

    @Test
    void aChatEventBecomesAWorldEventTurnWithItsSpeaker() {
        PresenceWorldEventPayload event = chat("uuid-1", "村民甲", "有人在家吗");

        DubheRawTurn turn = mapper.turns(SCOPE, event).findFirst().orElseThrow();

        assertEquals("村民甲", turn.speakerName());
        assertEquals("有人在家吗", turn.content());
        assertTrue(turn.worldEventRole(), "a chat line reads as something that happened, not as a turn of ours");
    }

    @Test
    void theSameWordsFromTwoSendersStayTwoLines() {
        DubheRawTurn first = mapper.turns(SCOPE, chat("uuid-1", "甲", "在吗")).findFirst().orElseThrow();
        DubheRawTurn second = mapper.turns(SCOPE, chat("uuid-2", "乙", "在吗")).findFirst().orElseThrow();

        assertNotEquals(first.id(), second.id(), "the sender is part of the identity, not only the words");
    }

    @Test
    void theSameLineProjectsToTheSameIdentity() {
        // A redelivery carries the event it is a redelivery of, timestamp included: two payloads built a
        // millisecond apart are two events, not one repeated line.
        PresenceWorldEventPayload line = chat("uuid-1", "甲", "在吗");
        DubheRawTurn first = mapper.turns(SCOPE, line).findFirst().orElseThrow();
        DubheRawTurn second = mapper.turns(SCOPE, line).findFirst().orElseThrow();

        assertEquals(first.id(), second.id(), "a redelivery of one line must not read as two");
    }

    @Test
    void projectsEveryGroupAndGivesEachRepeatedLineItsOwnStableId() {
        var a = chat("player", "Player", "A");
        var b = chat("player", "Player", "B");
        var event = new PresenceWorldEventPayload(a.eventId(), a.eventType(), a.playerId(), "", 1L,
                java.util.List.of(a.occurrences().getFirst(), b.occurrences().getFirst(),
                        new PresenceWorldEventPayload.Occurrence(2, a.values())));
        var turns = mapper.turns(SCOPE, event).toList();
        assertEquals(java.util.List.of("A", "B", "A", "A"), turns.stream().map(DubheRawTurn::content).toList());
        assertEquals(4, turns.stream().map(DubheRawTurn::id).distinct().count());
    }

    private static PresenceWorldEventPayload chat(String senderId, String senderName, String text) {
        return new PresenceWorldEventPayload(null, PresenceWorldEventPayload.EVENT_CHAT_MESSAGE,
                senderId, "", 1L, Map.of(
                        PresenceWorldEventPayload.VALUE_SENDER_ID, senderId,
                        PresenceWorldEventPayload.VALUE_SENDER_NAME, senderName,
                        PresenceWorldEventPayload.VALUE_TEXT, text));
    }
}
