package com.rheinmetal.tianshu.presence.payload;

import com.rheinmetal.tianshu.presence.model.PresenceContextSnapshot;
import com.rheinmetal.tianshu.presence.model.PresenceContextAvailability;
import com.rheinmetal.tianshu.presence.model.PresenceScreenKind;
import com.rheinmetal.tianshu.presence.model.PresenceTargetKind;
import com.rheinmetal.tianshu.presence.model.PresenceTargetSnapshot;
import com.rheinmetal.tianshu.protocol.ITianshuPayload;

import java.util.List;

/**
 * The turn-relevant slice of what the player is doing right now, pushed when it changes.
 *
 * <p>This is not a context snapshot: it carries only what a turn needs — the crosshair target, the held and
 * equipped items, the interaction keys and the open screen — so that the arbiter can keep a live pre-winner and
 * freeze the same frame when the player speaks, without asking presence for a full capture. Inventory, effects and
 * the world environment stay out of it.</p>
 *
 * <p>The display names and the crosshair distance travel along because a frozen digest is also what the delivery
 * carries to the answering module, and wording needs names rather than ids. No claim condition reads them, and
 * {@link #sameInteraction(PresenceInteractionContextPayload)} ignores them: a renamed world or a player walking one
 * block closer is not a new interaction and must not cause another publish.</p>
 *
 * <p>{@link #occurredAtMillis} is left out of the comparison for the same reason: two pushes that differ only in
 * time describe the same situation.</p>
 */
public record PresenceInteractionContextPayload(
        String playerId,
        String dimensionId,
        String dimensionDisplayName,
        PresenceScreenKind screenKind,
        String heldItemId,
        String heldItemDisplayName,
        List<String> equippedItemIds,
        String crosshairEntityId,
        String crosshairEntityTypeId,
        String crosshairEntityDisplayName,
        double crosshairDistance,
        boolean crosshairHit,
        boolean interactionKeyDown,
        boolean sneaking,
        long occurredAtMillis,
        PresenceTargetSnapshot crosshairTarget,
        PresenceContextAvailability availability,
        long observedAtNanos
) implements ITianshuPayload {
    /** Keeps the target-kind payload constructor available to existing callers. */
    public PresenceInteractionContextPayload(
            String playerId,
            String dimensionId,
            String dimensionDisplayName,
            PresenceScreenKind screenKind,
            String heldItemId,
            String heldItemDisplayName,
            List<String> equippedItemIds,
            String crosshairEntityId,
            String crosshairEntityTypeId,
            String crosshairEntityDisplayName,
            double crosshairDistance,
            boolean crosshairHit,
            boolean interactionKeyDown,
            boolean sneaking,
            long occurredAtMillis,
            PresenceTargetSnapshot crosshairTarget,
            PresenceContextAvailability availability
    ) {
        this(playerId, dimensionId, dimensionDisplayName, screenKind, heldItemId, heldItemDisplayName,
                equippedItemIds, crosshairEntityId, crosshairEntityTypeId, crosshairEntityDisplayName,
                crosshairDistance, crosshairHit, interactionKeyDown, sneaking, occurredAtMillis,
                crosshairTarget, availability, System.nanoTime());
    }

    /** Keeps the pre-target-kind payload constructor available to existing callers. */
    public PresenceInteractionContextPayload(
            String playerId,
            String dimensionId,
            String dimensionDisplayName,
            PresenceScreenKind screenKind,
            String heldItemId,
            String heldItemDisplayName,
            List<String> equippedItemIds,
            String crosshairEntityId,
            String crosshairEntityTypeId,
            String crosshairEntityDisplayName,
            double crosshairDistance,
            boolean crosshairHit,
            boolean interactionKeyDown,
            boolean sneaking,
            long occurredAtMillis
    ) {
        this(
                playerId,
                dimensionId,
                dimensionDisplayName,
                screenKind,
                heldItemId,
                heldItemDisplayName,
                equippedItemIds,
                crosshairEntityId,
                crosshairEntityTypeId,
                crosshairEntityDisplayName,
                crosshairDistance,
                crosshairHit,
                interactionKeyDown,
                sneaking,
                occurredAtMillis,
                new PresenceTargetSnapshot(crosshairEntityId, crosshairEntityTypeId, crosshairEntityDisplayName,
                        crosshairDistance, crosshairHit),
                legacyAvailability(playerId),
                System.nanoTime()
        );
    }

    public PresenceInteractionContextPayload {
        playerId = clean(playerId);
        dimensionId = clean(dimensionId);
        dimensionDisplayName = clean(dimensionDisplayName);
        screenKind = screenKind == null ? PresenceScreenKind.NONE : screenKind;
        heldItemId = clean(heldItemId);
        heldItemDisplayName = clean(heldItemDisplayName);
        equippedItemIds = equippedItemIds == null ? List.of() : List.copyOf(equippedItemIds.stream()
                .filter(value -> value != null && !value.isBlank())
                .map(String::trim)
                .toList());
        PresenceTargetSnapshot target = crosshairTarget == null
                ? new PresenceTargetSnapshot(crosshairEntityId, crosshairEntityTypeId, crosshairEntityDisplayName,
                        crosshairDistance, crosshairHit)
                : crosshairTarget;
        crosshairTarget = target;
        crosshairEntityId = target.entityId();
        crosshairEntityTypeId = target.entityTypeId();
        crosshairEntityDisplayName = target.displayName();
        crosshairDistance = target.distance();
        crosshairHit = target.crosshairTarget() && target.kind() == PresenceTargetKind.ENTITY;
        availability = availability == null ? PresenceContextAvailability.UNKNOWN : availability;
        occurredAtMillis = occurredAtMillis > 0L ? occurredAtMillis : System.currentTimeMillis();
        observedAtNanos = observedAtNanos == 0L ? System.nanoTime() : observedAtNanos;
    }

    public static PresenceInteractionContextPayload from(PresenceContextSnapshot snapshot) {
        PresenceContextAvailability availability = snapshot.playerId().isBlank()
                ? PresenceContextAvailability.WORLD_UNAVAILABLE
                : PresenceContextAvailability.AVAILABLE;
        return from(snapshot, availability);
    }

    public static PresenceInteractionContextPayload from(
            PresenceContextSnapshot snapshot,
            PresenceContextAvailability availability
    ) {
        PresenceTargetSnapshot target = snapshot.crosshairTarget();
        return new PresenceInteractionContextPayload(
                snapshot.playerId(),
                snapshot.dimensionId(),
                snapshot.dimensionDisplayName(),
                snapshot.screenKind(),
                snapshot.heldItemId(),
                snapshot.heldItemDisplayName(),
                snapshot.equippedItemIds(),
                target.entityId(),
                target.entityTypeId(),
                target.displayName(),
                target.distance(),
                target.present(),
                snapshot.interactionKeyDown(),
                snapshot.sneaking(),
                snapshot.capturedAtMillis(),
                target,
                availability
        );
    }

    public static PresenceInteractionContextPayload empty(
            String playerId,
            PresenceContextAvailability availability,
            long occurredAtMillis
    ) {
        return new PresenceInteractionContextPayload(
                playerId,
                "",
                "",
                PresenceScreenKind.NONE,
                "",
                "",
                List.of(),
                "",
                "",
                "",
                0.0D,
                false,
                false,
                false,
                occurredAtMillis,
                PresenceTargetSnapshot.empty(),
                availability
        );
    }

    public boolean worldAvailable() {
        return availability.worldAvailable(!playerId.isBlank());
    }

    /** Keeps the last successfully sampled facts while marking that the current read failed. */
    public PresenceInteractionContextPayload withAvailability(PresenceContextAvailability value) {
        return new PresenceInteractionContextPayload(
                playerId,
                dimensionId,
                dimensionDisplayName,
                screenKind,
                heldItemId,
                heldItemDisplayName,
                equippedItemIds,
                crosshairEntityId,
                crosshairEntityTypeId,
                crosshairEntityDisplayName,
                crosshairDistance,
                crosshairHit,
                interactionKeyDown,
                sneaking,
                occurredAtMillis,
                crosshairTarget,
                value,
                System.nanoTime()
        );
    }

    /** Whether two pushes describe the same interaction, ignoring when they were captured and how they read. */
    public boolean sameInteraction(PresenceInteractionContextPayload other) {
        return other != null
                && playerId.equals(other.playerId())
                && dimensionId.equals(other.dimensionId())
                && screenKind == other.screenKind()
                && heldItemId.equals(other.heldItemId())
                && equippedItemIds.equals(other.equippedItemIds())
                && crosshairTarget.sameInteractionTarget(other.crosshairTarget())
                && interactionKeyDown == other.interactionKeyDown()
                && sneaking == other.sneaking()
                && availability == other.availability();
    }

    private static PresenceContextAvailability legacyAvailability(String playerId) {
        return playerId == null || playerId.isBlank()
                ? PresenceContextAvailability.WORLD_UNAVAILABLE
                : PresenceContextAvailability.AVAILABLE;
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }
}
