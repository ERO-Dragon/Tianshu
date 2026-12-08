package com.rheinmetal.tianshu.dubhe.shared.producer;

import com.rheinmetal.tianshu.dubhe.shared.event.DubheEventText;
import com.rheinmetal.tianshu.dubhe.shared.event.DubheEventTexts;
import com.rheinmetal.tianshu.dubhe.shared.event.DubheEventValues;
import com.rheinmetal.tianshu.presence.payload.PresenceWorldEventPayload;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Turns one presence world event into one line of the event layer.
 *
 * <p>The fact belongs to the presence module, the wording and the tier belong to this one: this table answers only
 * "which kind is this event, and which of its values words the line". Whether that line is spoken, deferred or
 * silently filed is decided by the tier table and the attention list, exactly as for a built-in event.</p>
 *
 * <p>A type that is not mapped here is not an event of its own — the caller keeps such a fact in the attached memory
 * instead. One fact therefore has one landing point, never two.</p>
 *
 * <p>Presence ships a second's worth of one kind as one payload built from groups, so what leaves here is a
 * {@link Batch}: one "count + name" fragment per group plus the summed count. The fragments are rendered one level
 * deep and joined by the service, which is what keeps a batch from running into the renderer's nesting cap.</p>
 */
public final class DubhePresenceEventMapper {

    /** Language key of one "count + name" fragment inside a batch line. */
    private static final String BATCH_ENTRY_KEY = "tianshu.dubhe.shared.event.batch.entry";

    /** Fragment template used when an occurrence happened exactly once: a count of one is noise. */
    private static final String BATCH_ENTRY_PLAIN_KEY = "tianshu.dubhe.shared.event.batch.entry.plain";

    /** Fragment template for a kind whose group carries two values ("who" and "what"): a chat line. */
    private static final String BATCH_ENTRY_PAIR_KEY = "tianshu.dubhe.shared.event.batch.pair";

    /** Presence event type to the kind it becomes and the values the sentence may take, first non-blank wins. */
    private static final Map<String, Rule> RULES = Map.ofEntries(
            Map.entry(PresenceWorldEventPayload.EVENT_ADVANCEMENT_UNLOCKED,
                    new Rule("tianshu:advancement", List.of(PresenceWorldEventPayload.VALUE_TITLE))),
            Map.entry(PresenceWorldEventPayload.EVENT_ITEM_CRAFTED,
                    new Rule("tianshu:item_crafted", List.of(
                            PresenceWorldEventPayload.VALUE_ITEM_NAME,
                            PresenceWorldEventPayload.VALUE_ITEM_ID))),
            Map.entry(PresenceWorldEventPayload.EVENT_PLAYER_DEATH,
                    new Rule("tianshu:death", List.of(PresenceWorldEventPayload.VALUE_DEATH_MESSAGE))),
            Map.entry(PresenceWorldEventPayload.EVENT_MOB_KILLED,
                    new Rule("tianshu:mob_killed", List.of(
                            PresenceWorldEventPayload.VALUE_ENTITY_NAME,
                            PresenceWorldEventPayload.VALUE_ENTITY_ID))),
            Map.entry(PresenceWorldEventPayload.EVENT_FISHING_CATCH,
                    new Rule("tianshu:fishing_catch", List.of(
                            PresenceWorldEventPayload.VALUE_ITEM_NAME,
                            PresenceWorldEventPayload.VALUE_ITEM_ID))),
            Map.entry(PresenceWorldEventPayload.EVENT_TAMED,
                    new Rule("tianshu:tamed", List.of(
                            PresenceWorldEventPayload.VALUE_ENTITY_NAME,
                            PresenceWorldEventPayload.VALUE_ENTITY_ID))),
            Map.entry(PresenceWorldEventPayload.EVENT_BLOCK_BROKEN,
                    new Rule("tianshu:block_break", List.of(
                            PresenceWorldEventPayload.VALUE_BLOCK_NAME,
                            PresenceWorldEventPayload.VALUE_BLOCK_ID))),
            Map.entry(PresenceWorldEventPayload.EVENT_BLOCK_PLACED,
                    new Rule("tianshu:block_place", List.of(
                            PresenceWorldEventPayload.VALUE_BLOCK_NAME,
                            PresenceWorldEventPayload.VALUE_BLOCK_ID))),
            Map.entry(PresenceWorldEventPayload.EVENT_CONTAINER_OPEN,
                    new Rule("tianshu:container_open", List.of())),
            Map.entry(PresenceWorldEventPayload.EVENT_MOUNT,
                    new Rule("tianshu:mount", List.of(
                            PresenceWorldEventPayload.VALUE_ENTITY_NAME,
                            PresenceWorldEventPayload.VALUE_ENTITY_ID))),
            Map.entry(PresenceWorldEventPayload.EVENT_DISMOUNT,
                    new Rule("tianshu:dismount", List.of(
                            PresenceWorldEventPayload.VALUE_ENTITY_NAME,
                            PresenceWorldEventPayload.VALUE_ENTITY_ID))),
            Map.entry(PresenceWorldEventPayload.EVENT_DIMENSION_CHANGED,
                    new Rule("tianshu:dimension_enter", List.of(
                            PresenceWorldEventPayload.VALUE_DIMENSION_NAME,
                            PresenceWorldEventPayload.VALUE_DIMENSION),
                            ValueShape.DIMENSION)),
            Map.entry(PresenceWorldEventPayload.EVENT_EFFECT_GAINED,
                    new Rule("tianshu:effect_gained", List.of(PresenceWorldEventPayload.VALUE_EFFECT_NAME))),
            Map.entry(PresenceWorldEventPayload.EVENT_EFFECT_EXPIRED,
                    new Rule("tianshu:effect_expired", List.of(PresenceWorldEventPayload.VALUE_EFFECT_NAME))),
            Map.entry(PresenceWorldEventPayload.EVENT_DAMAGE_TAKEN,
                    new Rule("tianshu:damage_taken", List.of(PresenceWorldEventPayload.VALUE_AMOUNT))),
            Map.entry(PresenceWorldEventPayload.EVENT_FALL_DAMAGE,
                    new Rule("tianshu:fall_damage", List.of(PresenceWorldEventPayload.VALUE_AMOUNT))),
            Map.entry(PresenceWorldEventPayload.EVENT_SLEEP,
                    new Rule("tianshu:sleep", List.of())),
            Map.entry(PresenceWorldEventPayload.EVENT_RESPAWN,
                    new Rule("tianshu:respawn", List.of(PresenceWorldEventPayload.VALUE_DIMENSION),
                            ValueShape.DIMENSION)),
            Map.entry(PresenceWorldEventPayload.EVENT_EAT_FOOD,
                    new Rule("tianshu:eat_food", List.of(
                            PresenceWorldEventPayload.VALUE_ITEM_NAME,
                            PresenceWorldEventPayload.VALUE_ITEM_ID))),
            Map.entry(PresenceWorldEventPayload.EVENT_WEATHER_CHANGE,
                    new Rule("tianshu:weather_change", List.of(PresenceWorldEventPayload.VALUE_TYPE),
                            ValueShape.WEATHER)),
            Map.entry(PresenceWorldEventPayload.EVENT_RARE_ITEM,
                    new Rule("tianshu:rare_item", List.of(
                            PresenceWorldEventPayload.VALUE_ITEM_NAME,
                            PresenceWorldEventPayload.VALUE_ITEM_ID))),
            Map.entry(PresenceWorldEventPayload.EVENT_EXP_LEVEL,
                    new Rule("tianshu:exp_level", List.of(PresenceWorldEventPayload.VALUE_LEVEL))),
            Map.entry(PresenceWorldEventPayload.EVENT_FRIEND_JOIN,
                    new Rule("tianshu:friend_join", List.of(PresenceWorldEventPayload.VALUE_PLAYER_NAME))),
            Map.entry(PresenceWorldEventPayload.EVENT_FRIEND_LEAVE,
                    new Rule("tianshu:friend_leave", List.of(PresenceWorldEventPayload.VALUE_PLAYER_NAME))),
            Map.entry(PresenceWorldEventPayload.EVENT_ITEM_PICKUP,
                    new Rule("tianshu:pickup", List.of(
                            PresenceWorldEventPayload.VALUE_ITEM_NAME,
                            PresenceWorldEventPayload.VALUE_ITEM_ID))),
            Map.entry(PresenceWorldEventPayload.EVENT_TRADE,
                    new Rule("tianshu:trade", List.of(
                            PresenceWorldEventPayload.VALUE_ITEM_NAME,
                            PresenceWorldEventPayload.VALUE_ITEM_ID))),
            Map.entry(PresenceWorldEventPayload.EVENT_BOSS_ENGAGE,
                    new Rule("tianshu:boss_engage", List.of(PresenceWorldEventPayload.VALUE_ENTITY_NAME))),
            Map.entry(PresenceWorldEventPayload.EVENT_CHAT_MESSAGE,
                    new Rule("tianshu:chat_message", List.of(
                            PresenceWorldEventPayload.VALUE_SENDER_NAME,
                            PresenceWorldEventPayload.VALUE_TEXT),
                            ValueShape.TEXT, Form.PAIR))
    );

    private DubhePresenceEventMapper() {
    }

    /** One payload as one line: the kind's template, one fragment per group, the summed count and the "more" suffix. */
    public record Batch(String kind, String lineKey, List<DubheEventText> parts, int totalCount, String moreKey) {
    }

    /** The suffix a shortened batch ends with, chosen by what the kind talks about. */
    private static String moreKeyFor(String kind) {
        return switch (kind) {
            case "tianshu:advancement" -> "tianshu.dubhe.shared.event.batch.more.achievement";
            case "tianshu:item_crafted", "tianshu:pickup", "tianshu:trade", "tianshu:fishing_catch" ->
                    "tianshu.dubhe.shared.event.batch.more.item";
            case "tianshu:block_break", "tianshu:block_place" -> "tianshu.dubhe.shared.event.batch.more.block";
            case "tianshu:mob_killed", "tianshu:tamed", "tianshu:mount", "tianshu:dismount", "tianshu:boss_engage" ->
                    "tianshu.dubhe.shared.event.batch.more.entity";
            default -> "tianshu.dubhe.shared.event.batch.more.other";
        };
    }

    /** {@link Batch} for this payload, or empty when its event type is not an event of its own. */
    public static Optional<Batch> batch(PresenceWorldEventPayload payload) {
        if (payload == null || payload.occurrences() == null || payload.occurrences().isEmpty()) {
            return Optional.empty();
        }
        Rule rule = RULES.get(payload.eventType());
        if (rule == null) {
            return Optional.empty();
        }
        String lineKey = DubheEventTexts.LINE_PREFIX + DubheEventTexts.kindSegment(rule.kind());
        List<DubheEventText> parts = new ArrayList<>(payload.occurrences().size());
        int total = 0;
        for (PresenceWorldEventPayload.Occurrence occurrence : payload.occurrences()) {
            total += occurrence.count();
            if (rule.form() == Form.PAIR) {
                // "who said what": both values word one fragment, because a chat line without its speaker is
                // indistinguishable from the assistant's own words in the history it lands in.
                List<String> values = rule.valueKeys().stream()
                        .limit(2)
                        .map(key -> occurrence.values().get(key))
                        .map(value -> value == null ? "" : value.trim())
                        .toList();
                if (values.size() == 2 && !values.get(0).isBlank() && !values.get(1).isBlank()) {
                    parts.add(DubheEventText.of(BATCH_ENTRY_PAIR_KEY, List.of(
                            DubheEventText.Arg.value(values.get(0)),
                            DubheEventText.Arg.value(values.get(1)))));
                }
                continue;
            }
            String detail = rule.valueKeys().stream()
                    .map(occurrence.values()::get)
                    .filter(value -> value != null && !value.isBlank())
                    .map(String::trim)
                    .findFirst()
                    .orElse("");
            if (detail.isEmpty()) {
                // A kind with no detail words itself as a whole sentence ("opened a container"); its groups add up to
                // one line with the total count instead of a fragment each.
                continue;
            }
            // A count of one is not worth saying ("1 个 探险时间"); it only appears once something repeated.
            DubheEventText.Arg detailArg = toArg(rule.shape(), detail);
            parts.add(occurrence.count() > 1
                    ? DubheEventText.of(BATCH_ENTRY_KEY,
                            List.of(DubheEventText.Arg.value(Integer.toString(occurrence.count())), detailArg))
                    : DubheEventText.of(BATCH_ENTRY_PLAIN_KEY, List.of(detailArg)));
        }
        return Optional.of(new Batch(rule.kind(), lineKey, parts, total, moreKeyFor(rule.kind())));
    }

    /**
     * The detail as an argument: a plain literal, or a language reference when the token is protocol vocabulary
     * rather than language (a weather state, a dimension id).
     */
    private static DubheEventText.Arg toArg(ValueShape shape, String detail) {
        return switch (shape) {
            case WEATHER -> DubheEventValues.weather(detail);
            case DIMENSION -> DubheEventValues.dimension(detail);
            case TEXT -> DubheEventText.Arg.value(detail);
        };
    }

    /** How the detail value is meant to be read; a value the language table must word is named, not pasted. */
    private enum ValueShape {
        /** Already language: an item name, a player name, a count. */
        TEXT,
        /** A protocol token the language table words: {@code rain} / {@code thunder} / {@code clear}. */
        WEATHER,
        /** A dimension id (or a name that must be shown as-is): {@code minecraft:overworld}. */
        DIMENSION
    }

    /** How many of the rule's values word one fragment. */
    private enum Form {
        /** One value: the preferred non-blank one ("count + name" on a repeat). */
        SINGLE,
        /** Two values that belong together, both required: "who said what". */
        PAIR
    }

    /**
     * One row of the table: the kind, which values of the event may word the line in preference order, and how
     * that value is meant to be read.
     */
    private record Rule(String kind, List<String> valueKeys, ValueShape shape, Form form) {
        private Rule(String kind, List<String> valueKeys) {
            this(kind, valueKeys, ValueShape.TEXT, Form.SINGLE);
        }

        private Rule(String kind, List<String> valueKeys, ValueShape shape) {
            this(kind, valueKeys, shape, Form.SINGLE);
        }
    }
}
