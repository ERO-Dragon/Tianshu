package com.rheinmetal.tianshu.dubhe.dialogue.currentinput;

import com.rheinmetal.tianshu.dubhe.DubheRequest;
import com.rheinmetal.tianshu.protocol.dialogue.context.DialogueContextAvailability;
import com.rheinmetal.tianshu.protocol.dialogue.context.DialogueCrosshairTarget;
import com.rheinmetal.tianshu.protocol.dialogue.context.DialogueEntityRef;
import com.rheinmetal.tianshu.protocol.dialogue.context.DialogueTargetKind;
import com.rheinmetal.tianshu.dubhe.dialogue.input.DubheDialogueInput;

public final class DubheDialogueInputMapper {
    public DubheRequest map(DubheDialogueInput delivery) {
        if (delivery == null) {
            return new DubheRequest("DUBHE.request", "", "", DubheInputSource.FORWARDED);
        }
        return new DubheRequest(requestKey(delivery), delivery.text(), deliverySnapshot(delivery), DubheInputSource.FORWARDED);
    }

    private String requestKey(DubheDialogueInput delivery) {
        String sessionId = delivery.sessionId() == null || delivery.sessionId().isBlank() ? "session" : delivery.sessionId();
        String turnId = delivery.turnId() == null || delivery.turnId().isBlank() ? "turn" : delivery.turnId();
        return "DUBHE." + sessionId + "." + turnId;
    }

    private String deliverySnapshot(DubheDialogueInput delivery) {
        StringBuilder builder = new StringBuilder();
        if (delivery.contextSnapshot() != null && !delivery.contextSnapshot().dimensionId().isBlank()) {
            appendLine(builder, "dimension=" + readable(delivery, delivery.contextSnapshot().dimensionId()));
        }
        if (delivery.contextSnapshot() != null) {
            appendLine(builder, "contextAvailability=" + delivery.contextSnapshot().availability().name());
        }
        appendCrosshairTarget(builder, delivery);
        // What the player actually said about a matched object is the best name to show: it is already in their
        // language and in their words. A payload with no object matches simply has no line, instead of falling back
        // to a registry id the model would have to decode.
        String matchedObjects = matchedObjectWords(delivery);
        if (!matchedObjects.isBlank()) {
            appendLine(builder, "matchedObjects=" + matchedObjects);
        }
        if (!delivery.matchedEntityRefs().isEmpty()) {
            appendLine(builder, "matchedEntities=" + delivery.matchedEntityRefs().stream()
                    .map(ref -> entitySummary(delivery, ref))
                    .filter(value -> !value.isBlank())
                    .collect(java.util.stream.Collectors.joining(", ")));
        }
        if (delivery.interactionHints() != null) {
            if (!delivery.interactionHints().heldItemId().isBlank()) {
                appendLine(builder, "heldItem=" + readable(delivery, delivery.interactionHints().heldItemId()));
            }
            if (delivery.interactionHints().crosshairHit()) {
                appendLine(builder, "crosshairHit=true");
            }
            if (delivery.interactionHints().interactionKeyDown()) {
                appendLine(builder, "interactionKeyDown=true");
            }
            if (delivery.interactionHints().targetDistance() > 0.0D) {
                appendLine(builder, "targetDistance=" + delivery.interactionHints().targetDistance());
            }
        }
        // Only which facts are available, never their values: the values reach the model as rendered prose in
        // the game-context section, and repeating them here as a machine dump would teach the model a data
        // format it has no use for while doubling the tokens those facts cost.
        if (delivery.contextSnapshot() != null && !delivery.contextSnapshot().facts().isEmpty()) {
            String factIds = delivery.contextSnapshot().facts().keySet().stream()
                    .filter(key -> key != null && !key.isBlank())
                    .map(String::trim)
                    .sorted()
                    .collect(java.util.stream.Collectors.joining(","));
            if (!factIds.isBlank()) {
                appendLine(builder, "facts=" + factIds);
            }
        }
        return builder.toString().trim();
    }

    private void appendCrosshairTarget(StringBuilder builder, DubheDialogueInput delivery) {
        if (delivery.contextSnapshot() == null) {
            return;
        }
        DialogueCrosshairTarget target = delivery.contextSnapshot().crosshairTarget();
        if (target == null) {
            return;
        }
        DialogueContextAvailability availability = delivery.contextSnapshot().availability();
        if (availability == DialogueContextAvailability.WORLD_UNAVAILABLE
                || availability == DialogueContextAvailability.CAPTURE_FAILED) {
            appendLine(builder, "crosshairTarget=UNAVAILABLE");
            return;
        }
        if (target.kind() == DialogueTargetKind.NONE) {
            appendLine(builder, "crosshairTarget=" + (availability == DialogueContextAvailability.AVAILABLE
                    ? "NONE" : "UNKNOWN"));
            return;
        }
        appendLine(builder, "crosshairTargetKind=" + target.kind());
        if (target.kind() == DialogueTargetKind.BLOCK) {
            var block = target.block();
            appendLine(builder, "crosshairTargetId=" + block.blockId());
            String displayName = block.displayName().isBlank()
                    ? readable(delivery, block.blockId())
                    : block.displayName();
            appendLine(builder, "crosshairTargetName=" + displayName);
            appendLine(builder, "crosshairTargetBlockPosition=" + block.x() + "," + block.y() + "," + block.z());
            return;
        }
        if (target.kind() == DialogueTargetKind.ENTITY) {
            DialogueEntityRef entity = target.entity();
            appendLine(builder, "crosshairTargetEntityId=" + entity.entityId());
            appendLine(builder, "crosshairTargetType=" + entity.entityTypeId());
            appendLine(builder, "crosshairTargetName=" + entitySummary(delivery, entity));
            appendLine(builder, "crosshairTargetDistance=" + entity.distance());
        }
    }

    private void appendLine(StringBuilder builder, String line) {
        String safeLine = singleLine(line);
        if (safeLine.isBlank()) {
            return;
        }
        if (builder.length() > 0) {
            builder.append('\n');
        }
        builder.append(safeLine);
    }

    private static String singleLine(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        StringBuilder result = new StringBuilder(value.length());
        boolean pendingSpace = false;
        for (int index = 0; index < value.length();) {
            int codePoint = value.codePointAt(index);
            index += Character.charCount(codePoint);
            if (Character.isISOControl(codePoint) || codePoint == '\u2028' || codePoint == '\u2029'
                    || Character.isWhitespace(codePoint)) {
                pendingSpace = result.length() > 0;
                continue;
            }
            if (pendingSpace) {
                result.append(' ');
                pendingSpace = false;
            }
            result.appendCodePoint(codePoint);
        }
        return result.toString();
    }

    /**
     * Display name, then a readable form of the id, then nothing.
     *
     * <p>The one place this degeneration exists: the platform resolves a localized name and hands it over in
     * {@link DialogueDeliveryPayload#displayNames()}, and whatever it could not resolve degrades here to the id's own
     * words. A raw {@code namespace:path} is never shown to the model: a player hears "diamond sword", so the model
     * should read the same thing.</p>
     */
    private String readable(DubheDialogueInput delivery, String id) {
        if (id == null || id.isBlank()) {
            return "";
        }
        String trimmed = id.trim();
        String display = displayName(delivery, trimmed);
        return display.isBlank() ? readableId(trimmed) : display;
    }

    private String displayName(DubheDialogueInput delivery, String id) {
        if (delivery.displayNames() == null) {
            return "";
        }
        String display = delivery.displayNames().get(id);
        return display == null ? "" : display.trim();
    }

    /** {@code minecraft:diamond_sword} becomes {@code diamond sword}: keep the words, drop the machine syntax. */
    private String readableId(String id) {
        int colon = id.indexOf(':');
        String path = colon >= 0 && colon + 1 < id.length() ? id.substring(colon + 1) : id;
        return path.replace('_', ' ').replace('/', ' ').trim();
    }

    /** The words the player used for the matched objects, in match order and without repeats. */
    private static String matchedObjectWords(DubheDialogueInput delivery) {
        if (delivery == null || delivery.objectMatches() == null || delivery.objectMatches().isEmpty()) {
            return "";
        }
        return delivery.objectMatches().stream()
                .map(match -> match.spokenWord())
                .filter(word -> word != null && !word.isBlank())
                .distinct()
                .collect(java.util.stream.Collectors.joining(", "));
    }

    /**
     * What the player is looking at, named the way they would name it.
     *
     * <p>The entity's instance id is deliberately absent: it identifies which zombie this is, not what it is, and a UUID
     * in the prompt is noise the model cannot use. When neither a display name nor a readable type id is available the
     * entry is dropped rather than filled with a machine identifier.</p>
     */
    private String entitySummary(DubheDialogueInput delivery, DialogueEntityRef ref) {
        if (ref == null) {
            return "";
        }
        String display = ref.displayName() == null ? "" : ref.displayName().trim();
        return display.isBlank() ? readable(delivery, ref.entityTypeId()) : display;
    }
}
