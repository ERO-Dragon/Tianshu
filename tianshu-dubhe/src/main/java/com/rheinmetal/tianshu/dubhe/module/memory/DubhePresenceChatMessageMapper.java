package com.rheinmetal.tianshu.dubhe.module.memory;

import com.rheinmetal.tianshu.dubhe.shared.scope.DubheScope;
import com.rheinmetal.tianshu.dubhe.module.recentdialogue.DubheRawTurn;
import com.rheinmetal.tianshu.presence.payload.PresenceWorldEventPayload;

import java.util.Map;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * Maps a chat line — now one kind of presence world event — into the recent-dialogue history.
 *
 * <p>Chat arrives as an event whose type says "someone spoke" and whose values carry who and what, so this is
 * a projection of one event shape rather than a second payload kind. It lands in history rather than memory
 * because a chat line is something said, and the model reads said things in order.</p>
 */
public final class DubhePresenceChatMessageMapper {

    public Stream<DubheRawTurn> turns(DubheScope scope, PresenceWorldEventPayload payload) {
        return IntStream.range(0, payload.occurrences().size()).boxed().flatMap(index -> {
            var occurrence = payload.occurrences().get(index);
            return IntStream.range(0, occurrence.count()).mapToObj(repeat ->
                    turn(scope, payload, occurrence.values(), index, repeat));
        }).limit(PresenceWorldEventPayload.MAX_WINDOW_ENTRIES);
    }

    private DubheRawTurn turn(DubheScope scope, PresenceWorldEventPayload payload,
                              Map<String, String> values, int index, int repeat) {
        String senderName = values.getOrDefault(PresenceWorldEventPayload.VALUE_SENDER_NAME, "");
        String text = values.getOrDefault(PresenceWorldEventPayload.VALUE_TEXT, "");
        return DubheRawTurn.worldEvent(
                scope,
                senderName,
                text,
                payload.occurredAtMillis(),
                "presence.chat:" + payload.eventId() + ":" + index + ":" + repeat
        );
    }
}
