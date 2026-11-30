package com.rheinmetal.tianshu.lab.bridge.presence;

import com.rheinmetal.tianshu.presence.payload.PresenceWorldEventPayload;
import com.rheinmetal.tianshu.protocol.payload.WorldEventPayload;

import java.util.Map;
import java.util.stream.Collectors;

/**
 * Writes both halves of the world-event chain to the game log, so a run leaves evidence behind.
 *
 * <p>The acceptance plan asks an operator to correlate a real in-game action with what the collector produced
 * and with what presence re-published a second later. Neither side logs that by itself, and a bench that only
 * asserts inside a probe cannot show a field. Two kinds of line close that gap without touching either module:</p>
 *
 * <ul>
 *   <li>{@code raw} is the platform's {@code GAME.WORLD_EVENT} — one occurrence, straight from the collector;</li>
 *   <li>{@code agg} is presence's {@code PRESENCE.WORLD_EVENT} — the one-second window, with the occurrence
 *   groups that say how many identical inputs it folded together.</li>
 * </ul>
 *
 * <p>Each event is a short header line followed by one line per field or group. The game log cuts a line at
 * roughly 115 characters, so a single long line would silently lose the very values the acceptance is about;
 * keeping every line short is what makes the printed fields trustworthy. Player ids are shortened to eight
 * characters for the same reason — the dimension and the values are what identify the run.</p>
 *
 * <p>Both kinds start with {@code [lab][world_event]} so one run can be grepped out of a full log, and a group
 * prints as {@code Nx{...}} so a group count and a {@code values.count} can never be read as the same number.</p>
 */
public final class LabWorldEventLog {
    private static final String PREFIX = "[lab][world_event] ";
    private static final System.Logger LOG = System.getLogger("tianshu.lab.world_event");

    /**
     * One line saying the evidence channel is attached.
     *
     * <p>An empty event section has two very different causes — nothing happened, or the bench never subscribed —
     * and a run that cannot tell them apart wastes a whole launch. This line makes the attached case unambiguous.
     * </p>
     */
    public static void subscribed() {
        log(PREFIX + "attached raw=" + WorldEventPayload.TOPIC + " agg=" + com.rheinmetal.tianshu.presence
                .protocol.PresenceTopics.WORLD_EVENT);
    }

    public static void raw(String sourceId, WorldEventPayload payload) {
        if (payload == null) {
            return;
        }
        log(PREFIX + "raw kind=" + payload.eventType()
                + " source=" + blank(sourceId)
                + " player=" + shortId(payload.playerId())
                + " dim=" + dimension(payload.dimensionId()));
        for (Map.Entry<String, String> value : sorted(payload.values())) {
            log(PREFIX + "raw.value " + value.getKey() + "=" + safe(value.getValue()));
        }
    }

    public static void aggregated(String sourceId, PresenceWorldEventPayload payload) {
        if (payload == null) {
            return;
        }
        log(PREFIX + "agg kind=" + payload.eventType()
                + " source=" + blank(sourceId)
                + " player=" + shortId(payload.playerId())
                + " dim=" + dimension(payload.dimensionId())
                + " total=" + payload.totalCount());
        int index = 0;
        for (PresenceWorldEventPayload.Occurrence occurrence : payload.occurrences()) {
            log(PREFIX + "agg.group[" + index + "] count=" + occurrence.count());
            for (Map.Entry<String, String> value : sorted(occurrence.values())) {
                log(PREFIX + "agg.group[" + index + "]." + value.getKey() + "=" + safe(value.getValue()));
            }
            index++;
        }
    }

    private static java.util.List<Map.Entry<String, String>> sorted(Map<String, String> values) {
        if (values == null) {
            return java.util.List.of();
        }
        return values.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .collect(Collectors.toList());
    }

    private static String shortId(String value) {
        String trimmed = value == null ? "" : value.trim();
        if (trimmed.isEmpty()) {
            return "-";
        }
        return trimmed.length() <= 8 ? trimmed : trimmed.substring(0, 8);
    }

    private static void log(String line) {
        LOG.log(System.Logger.Level.INFO, line);
    }

    /**
     * Prints the dimension id in full.
     *
     * <p>Shortening it would make "the nether" and "the overworld" indistinguishable, which is exactly what a
     * {@code dimension_changed} line has to answer, so this one field is never trimmed.</p>
     */
    private static String dimension(String value) {
        return value == null || value.isBlank() ? "-" : value.trim();
    }

    /**
     * Keeps a localized value readable across the log's platform charset.
     *
     * <p>The game log is written in the operating system's charset, so a Chinese item or entity name would come
     * out as replacement characters and the acceptance could not tell "the name is right" from "the name was
     * destroyed by the log". Escaping everything outside printable ASCII makes the printed text exact: the
     * reader turns the backslash-u escapes back into the original string.</p>
     */
    private static String safe(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        StringBuilder escaped = new StringBuilder(value.length() + 8);
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            if (character < 0x20 || character > 0x7E) {
                escaped.append(String.format(java.util.Locale.ROOT, "\\u%04X", (int) character));
            } else {
                escaped.append(character);
            }
        }
        return escaped.toString();
    }

    private static String blank(String value) {
        return value == null || value.isBlank() ? "-" : value.trim();
    }

    private LabWorldEventLog() {
    }
}