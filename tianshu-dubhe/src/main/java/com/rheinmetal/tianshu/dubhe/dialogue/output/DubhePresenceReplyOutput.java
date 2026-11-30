package com.rheinmetal.tianshu.dubhe.dialogue.output;

import com.rheinmetal.tianshu.dubhe.DubheParticipantRegistrar;
import com.rheinmetal.tianshu.presence.PresenceReplyPublisher;
import com.rheinmetal.tianshu.presence.payload.PresenceReplyPayload;
import com.rheinmetal.tianshu.presence.payload.PresenceReplyPayload.Message;
import com.rheinmetal.tianshu.presence.payload.PresenceReplyPayload.Role;

import java.util.UUID;
import java.util.function.Function;

/** Picks the two dialogue messages independently when the turn starts. */
public final class DubhePresenceReplyOutput {
    private final PresenceReplyPublisher publisher;
    private final Function<String, String> labels;
    private final DubheOutputSettings settings;

    public DubhePresenceReplyOutput(PresenceReplyPublisher publisher, Function<String, String> labels,
                                    DubheOutputSettings settings) {
        this.publisher = publisher;
        this.labels = labels;
        this.settings = settings;
    }

    PresenceReplyPublisher.Stream begin(DubheOutputContext context) {
        boolean player = settings.playerBubbleEnabled() && !context.playerText().isBlank();
        boolean partner = settings.partnerBubbleEnabled();
        if (!player && !partner) return null;
        // Dialogue turn ids are scoped to a conversation. This id distinguishes simultaneous sessions.
        String id = UUID.randomUUID().toString();
        String turn = context.turnId();
        if (turn.isBlank() || turn.length() > 256) turn = id;
        if (player) {
            String name = context.playerName().isBlank() ? labels.apply("tianshu.gui.dubhe.output.player") : context.playerName();
            var message = new Message(turn, id, Role.PLAYER, name, "", context.startedAtMillis());
            publisher.publish(new PresenceReplyPayload(message, 0, PresenceReplyPayload.Phase.COMPLETE, context.playerText()));
        }
        if (!partner) return null;
        String name = labels.apply(DubheParticipantRegistrar.DISPLAY_NAME_KEY);
        return publisher.stream(new Message(turn, id, Role.PARTNER, name, "", context.startedAtMillis()));
    }
}
