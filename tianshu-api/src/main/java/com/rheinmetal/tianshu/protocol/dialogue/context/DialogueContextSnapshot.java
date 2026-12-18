package com.rheinmetal.tianshu.protocol.dialogue.context;

import java.util.List;
import java.util.Map;

public record DialogueContextSnapshot(
        String playerId,
        String dimensionId,
        List<DialogueEntityRef> entityRefs,
        List<String> equippedItemIds,
        Map<String, String> facts,
        DialogueCrosshairTarget crosshairTarget,
        DialogueContextAvailability availability,
        long sampledAtMillis,
        long speechStartedAtMillis,
        DialogueScreenKind screenKind
) {
    public DialogueContextSnapshot(
            String playerId,
            String dimensionId,
            List<DialogueEntityRef> entityRefs,
            List<String> equippedItemIds,
            Map<String, String> facts
    ) {
        this(playerId, dimensionId, entityRefs, equippedItemIds, facts,
                inferTarget(entityRefs), inferAvailability(playerId, dimensionId, entityRefs, equippedItemIds, facts),
                0L, 0L, DialogueScreenKind.NONE);
    }

    public DialogueContextSnapshot {
        playerId = sanitize(playerId);
        dimensionId = sanitize(dimensionId);
        entityRefs = entityRefs == null ? List.of() : List.copyOf(entityRefs);
        equippedItemIds = equippedItemIds == null ? List.of() : List.copyOf(equippedItemIds.stream().filter(value -> value != null && !value.isBlank()).map(String::trim).toList());
        facts = facts == null ? Map.of() : Map.copyOf(facts);
        crosshairTarget = crosshairTarget == null ? DialogueCrosshairTarget.none() : crosshairTarget;
        availability = availability == null ? DialogueContextAvailability.UNKNOWN : availability;
        sampledAtMillis = Math.max(0L, sampledAtMillis);
        speechStartedAtMillis = Math.max(0L, speechStartedAtMillis);
        screenKind = screenKind == null ? DialogueScreenKind.NONE : screenKind;
    }

    public static DialogueContextSnapshot empty(String playerId) {
        return new DialogueContextSnapshot(playerId, "", List.of(), List.of(), Map.of(),
                DialogueCrosshairTarget.none(), DialogueContextAvailability.UNKNOWN, 0L, 0L, DialogueScreenKind.NONE);
    }

    public DialogueContextSnapshot withPlayerId(String value) {
        return new DialogueContextSnapshot(value, dimensionId, entityRefs, equippedItemIds, facts,
                crosshairTarget, availability, sampledAtMillis, speechStartedAtMillis, screenKind);
    }

    public DialogueContextSnapshot withSpeechStartedAtMillis(long value) {
        return new DialogueContextSnapshot(playerId, dimensionId, entityRefs, equippedItemIds, facts,
                crosshairTarget, availability, sampledAtMillis, value, screenKind);
    }

    private static DialogueCrosshairTarget inferTarget(List<DialogueEntityRef> entityRefs) {
        if (entityRefs == null) {
            return DialogueCrosshairTarget.none();
        }
        return entityRefs.stream()
                .filter(ref -> ref != null && ref.crosshairTarget())
                .findFirst()
                .map(DialogueCrosshairTarget::entity)
                .orElseGet(DialogueCrosshairTarget::none);
    }

    private static DialogueContextAvailability inferAvailability(
            String playerId,
            String dimensionId,
            List<DialogueEntityRef> entityRefs,
            List<String> equippedItemIds,
            Map<String, String> facts
    ) {
        return hasText(playerId) || hasText(dimensionId)
                || (entityRefs != null && !entityRefs.isEmpty())
                || (equippedItemIds != null && !equippedItemIds.isEmpty())
                || (facts != null && !facts.isEmpty())
                ? DialogueContextAvailability.AVAILABLE
                : DialogueContextAvailability.UNKNOWN;
    }

    private static String sanitize(String value) {
        return value == null ? "" : value.trim();
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
