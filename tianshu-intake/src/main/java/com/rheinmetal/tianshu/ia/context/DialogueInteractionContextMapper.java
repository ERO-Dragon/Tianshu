package com.rheinmetal.tianshu.ia.context;

import com.rheinmetal.tianshu.protocol.dialogue.context.DialogueContextFrame;
import com.rheinmetal.tianshu.protocol.dialogue.context.DialogueContextSnapshot;
import com.rheinmetal.tianshu.protocol.dialogue.context.DialogueBlockRef;
import com.rheinmetal.tianshu.protocol.dialogue.context.DialogueCrosshairTarget;
import com.rheinmetal.tianshu.protocol.dialogue.context.DialogueContextAvailability;
import com.rheinmetal.tianshu.protocol.dialogue.context.DialogueEntityRef;
import com.rheinmetal.tianshu.protocol.dialogue.context.DialogueInteractionHints;
import com.rheinmetal.tianshu.protocol.dialogue.context.DialogueScreenKind;
import com.rheinmetal.tianshu.protocol.dialogue.context.DialogueTargetKind;
import com.rheinmetal.tianshu.presence.payload.PresenceInteractionContextPayload;
import com.rheinmetal.tianshu.presence.model.PresenceContextAvailability;
import com.rheinmetal.tianshu.presence.model.PresenceScreenKind;
import com.rheinmetal.tianshu.presence.model.PresenceTargetKind;
import com.rheinmetal.tianshu.presence.model.PresenceTargetSnapshot;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Turns the pushed interaction digest into the context a turn is arbitrated against.
 *
 * <p>The digest is the same frame the pre-winner on screen was computed from, so using it here is what keeps "the
 * participant shown" and "the participant that gets the turn" from drifting apart. It is a deliberately small
 * record: it carries exactly the interaction plus the names a delivery needs, so the frame it produces is the whole
 * context of a turn — there is no second capture to merge with, and no field of it can disagree with the marker.</p>
 */
public final class DialogueInteractionContextMapper {
    public DialogueContextFrame toFrame(PresenceInteractionContextPayload payload) {
        if (payload == null) {
            return DialogueContextFrame.empty("");
        }
        PresenceTargetSnapshot sourceTarget = payload.crosshairTarget();
        DialogueCrosshairTarget target = crosshairTarget(sourceTarget);
        List<DialogueEntityRef> entityRefs = target.kind() == DialogueTargetKind.ENTITY
                ? List.of(target.entity())
                : List.of();
        boolean entityTargeted = target.kind() == DialogueTargetKind.ENTITY;
        DialogueInteractionHints hints = new DialogueInteractionHints(
                payload.heldItemId(),
                entityTargeted,
                payload.interactionKeyDown(),
                payload.sneaking(),
                entityTargeted ? target.entity().distance() : 0.0D
        );
        DialogueContextSnapshot snapshot = new DialogueContextSnapshot(
                payload.playerId(),
                payload.dimensionId(),
                entityRefs,
                payload.equippedItemIds(),
                Map.of(),
                target,
                availability(payload.availability()),
                payload.occurredAtMillis(),
                0L,
                screenKind(payload.screenKind())
        );
        return new DialogueContextFrame(hints, snapshot, displayNames(payload));
    }

    private static DialogueCrosshairTarget crosshairTarget(PresenceTargetSnapshot target) {
        if (target == null) {
            return DialogueCrosshairTarget.none();
        }
        return switch (target.kind()) {
            case NONE -> DialogueCrosshairTarget.none();
            case ENTITY -> DialogueCrosshairTarget.entity(new DialogueEntityRef(
                    target.entityId(), target.entityTypeId(), target.displayName(), target.distance(), true));
            case BLOCK -> DialogueCrosshairTarget.block(new DialogueBlockRef(
                    target.blockId(), target.blockDisplayName(), target.blockX(), target.blockY(), target.blockZ()));
        };
    }

    private static DialogueScreenKind screenKind(PresenceScreenKind screenKind) {
        if (screenKind == null) {
            return DialogueScreenKind.NONE;
        }
        return switch (screenKind) {
            case NONE -> DialogueScreenKind.NONE;
            case PAUSE -> DialogueScreenKind.PAUSE;
            case CHAT -> DialogueScreenKind.CHAT;
            case INVENTORY -> DialogueScreenKind.INVENTORY;
            case CONTAINER -> DialogueScreenKind.CONTAINER;
            case SETTINGS -> DialogueScreenKind.SETTINGS;
            case OTHER -> DialogueScreenKind.OTHER;
        };
    }

    private static DialogueContextAvailability availability(PresenceContextAvailability availability) {
        if (availability == null) {
            return DialogueContextAvailability.UNKNOWN;
        }
        return switch (availability) {
            case UNKNOWN -> DialogueContextAvailability.UNKNOWN;
            case AVAILABLE -> DialogueContextAvailability.AVAILABLE;
            case WORLD_UNAVAILABLE -> DialogueContextAvailability.WORLD_UNAVAILABLE;
            case CAPTURE_FAILED -> DialogueContextAvailability.CAPTURE_FAILED;
        };
    }

    /**
     * The names a delivery needs, keyed by the id the delivery carries.
     *
     * <p>Without this map the wording would show registry ids for anything a frozen digest described, because the
     * digest replaces the capture that used to supply them. Only pairs where both halves are present are recorded:
     * a missing name degrades to the id's own words, a fabricated one would be worse.</p>
     */
    private static Map<String, String> displayNames(PresenceInteractionContextPayload payload) {
        Map<String, String> names = new LinkedHashMap<>();
        pair(names, payload.dimensionId(), payload.dimensionDisplayName());
        pair(names, payload.heldItemId(), payload.heldItemDisplayName());
        PresenceTargetSnapshot target = payload.crosshairTarget();
        if (target != null && target.kind() == PresenceTargetKind.ENTITY) {
            pair(names, target.entityTypeId(), target.displayName());
        } else if (target != null && target.kind() == PresenceTargetKind.BLOCK) {
            pair(names, target.blockId(), target.blockDisplayName());
        }
        return Map.copyOf(names);
    }

    private static void pair(Map<String, String> names, String id, String name) {
        if (!id.isBlank() && !name.isBlank()) {
            names.putIfAbsent(id, name);
        }
    }
}
