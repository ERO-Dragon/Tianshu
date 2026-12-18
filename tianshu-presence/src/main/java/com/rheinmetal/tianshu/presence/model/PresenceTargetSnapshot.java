package com.rheinmetal.tianshu.presence.model;

public record PresenceTargetSnapshot(
        PresenceTargetKind kind,
        String entityId,
        String entityTypeId,
        String displayName,
        double distance,
        boolean crosshairTarget,
        String blockId,
        String blockDisplayName,
        int blockX,
        int blockY,
        int blockZ
) {
    /** Keeps the pre-target-kind entity constructor available to existing callers. */
    public PresenceTargetSnapshot(
            String entityId,
            String entityTypeId,
            String displayName,
            double distance,
            boolean crosshairTarget
    ) {
        this(
                legacyKind(crosshairTarget),
                entityId,
                entityTypeId,
                displayName,
                distance,
                crosshairTarget,
                "",
                "",
                0,
                0,
                0
        );
    }

    public PresenceTargetSnapshot {
        kind = kind == null ? PresenceTargetKind.NONE : kind;
        entityId = clean(entityId);
        entityTypeId = clean(entityTypeId);
        displayName = clean(displayName);
        distance = Double.isFinite(distance) ? Math.max(0.0D, distance) : 0.0D;
        blockId = clean(blockId);
        blockDisplayName = clean(blockDisplayName);
        switch (kind) {
            case NONE -> {
                entityId = "";
                entityTypeId = "";
                displayName = "";
                distance = 0.0D;
                crosshairTarget = false;
                blockId = "";
                blockDisplayName = "";
                blockX = 0;
                blockY = 0;
                blockZ = 0;
            }
            case BLOCK -> {
                entityId = "";
                entityTypeId = "";
                displayName = "";
                distance = 0.0D;
                crosshairTarget = false;
            }
            case ENTITY -> {
                if (!crosshairTarget) {
                    throw new IllegalArgumentException("An entity target must represent a crosshair hit");
                }
                blockId = "";
                blockDisplayName = "";
                blockX = 0;
                blockY = 0;
                blockZ = 0;
            }
        }
    }

    public static PresenceTargetSnapshot empty() {
        return new PresenceTargetSnapshot(PresenceTargetKind.NONE, "", "", "", 0.0D, false,
                "", "", 0, 0, 0);
    }

    public static PresenceTargetSnapshot entity(
            String entityId,
            String entityTypeId,
            String displayName,
            double distance
    ) {
        return new PresenceTargetSnapshot(PresenceTargetKind.ENTITY, entityId, entityTypeId, displayName, distance,
                true, "", "", 0, 0, 0);
    }

    public static PresenceTargetSnapshot block(String blockId, String displayName, int x, int y, int z) {
        return new PresenceTargetSnapshot(PresenceTargetKind.BLOCK, "", "", "", 0.0D, false,
                blockId, displayName, x, y, z);
    }

    public boolean present() {
        return kind != PresenceTargetKind.NONE;
    }

    /** The legacy flag continues to mean that the target is an entity. */
    public boolean sameInteractionTarget(PresenceTargetSnapshot other) {
        if (other == null || kind != other.kind) {
            return false;
        }
        return switch (kind) {
            case NONE -> true;
            case BLOCK -> blockId.equals(other.blockId)
                    && (!blockId.isBlank() || blockDisplayName.equals(other.blockDisplayName))
                    && blockX == other.blockX
                    && blockY == other.blockY
                    && blockZ == other.blockZ;
            case ENTITY -> sameEntityIdentity(other)
                    && entityTypeId.equals(other.entityTypeId)
                    && crosshairTarget == other.crosshairTarget;
        };
    }

    private boolean sameEntityIdentity(PresenceTargetSnapshot other) {
        if (!entityId.isBlank() || !other.entityId.isBlank()) {
            return entityId.equals(other.entityId);
        }
        return displayName.equals(other.displayName);
    }

    private static PresenceTargetKind legacyKind(boolean crosshairTarget) {
        return crosshairTarget
                ? PresenceTargetKind.ENTITY
                : PresenceTargetKind.NONE;
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }
}
