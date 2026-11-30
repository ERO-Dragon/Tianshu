package com.rheinmetal.tianshu.presence.payload;

import com.rheinmetal.tianshu.protocol.ITianshuPayload;
import com.rheinmetal.tianshu.protocol.SizedPayload;

import java.util.Objects;

/** One display message. The envelope supplies the publisher identity. Complete carries authoritative text. */
public record PresenceReplyPayload(Message message, long sequence, Phase phase, String text)
        implements ITianshuPayload, SizedPayload {
    public enum Role { PLAYER, PARTNER }
    public enum Phase { APPEND, COMPLETE, CANCEL }
    public static final int TEXT_LIMIT = 2048;

    public record Message(String turnId, String messageId, Role role, String name, String icon, long startedAt) {
        public Message {
            if (turnId == null || turnId.isBlank() || turnId.length() > 256
                    || messageId == null || messageId.isBlank() || messageId.length() > 256 || startedAt <= 0) {
                throw new IllegalArgumentException("Invalid reply identity");
            }
            Objects.requireNonNull(role);
            name = limit(Objects.requireNonNullElse(name, "").strip(), 64);
            icon = Objects.requireNonNullElse(icon, "");
            if (icon.length() > 256) icon = "";
        }
    }

    public PresenceReplyPayload {
        Objects.requireNonNull(message);
        Objects.requireNonNull(phase);
        if (sequence < 0) throw new IllegalArgumentException("Negative reply sequence");
        text = limit(Objects.requireNonNullElse(text, ""), TEXT_LIMIT);
    }

    public static String limit(String value, int limit) {
        if (value.length() <= limit) return value;
        int end = limit - 1;
        if (end > 0 && Character.isHighSurrogate(value.charAt(end - 1))) end--;
        return value.substring(0, end) + "…";
    }

    @Override
    public int retainedBytes() {
        return 2 * (text.length() + message.turnId.length() + message.messageId.length()
                + message.name.length() + message.icon.length());
    }
}
