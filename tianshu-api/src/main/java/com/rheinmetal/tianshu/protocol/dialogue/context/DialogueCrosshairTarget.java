package com.rheinmetal.tianshu.protocol.dialogue.context;

/** A discriminated, version-independent value for the current crosshair target. */
public record DialogueCrosshairTarget(
        DialogueTargetKind kind,
        DialogueBlockRef block,
        DialogueEntityRef entity
) {
    private static final DialogueCrosshairTarget NONE = new DialogueCrosshairTarget(DialogueTargetKind.NONE, null, null);

    public DialogueCrosshairTarget {
        kind = kind == null ? DialogueTargetKind.NONE : kind;
        switch (kind) {
            case NONE -> {
                block = null;
                entity = null;
            }
            case BLOCK -> {
                if (block == null) {
                    throw new IllegalArgumentException("A block target requires a block reference");
                }
                entity = null;
            }
            case ENTITY -> {
                if (entity == null) {
                    throw new IllegalArgumentException("An entity target requires an entity reference");
                }
                block = null;
                entity = asCrosshairTarget(entity);
            }
        }
    }

    public static DialogueCrosshairTarget none() {
        return NONE;
    }

    public static DialogueCrosshairTarget block(DialogueBlockRef block) {
        return new DialogueCrosshairTarget(DialogueTargetKind.BLOCK, block, null);
    }

    public static DialogueCrosshairTarget entity(DialogueEntityRef entity) {
        return new DialogueCrosshairTarget(DialogueTargetKind.ENTITY, null, entity);
    }

    private static DialogueEntityRef asCrosshairTarget(DialogueEntityRef entity) {
        return entity.crosshairTarget() ? entity : new DialogueEntityRef(
                entity.entityId(), entity.entityTypeId(), entity.displayName(), entity.distance(), true);
    }
}
