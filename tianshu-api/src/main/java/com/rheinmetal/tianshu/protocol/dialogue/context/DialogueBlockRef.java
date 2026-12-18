package com.rheinmetal.tianshu.protocol.dialogue.context;

/** A block hit by the crosshair, represented only by stable values. The id may be blank when the platform cannot name it. */
public record DialogueBlockRef(String blockId, String displayName, int x, int y, int z) {
    public DialogueBlockRef {
        blockId = sanitize(blockId);
        displayName = sanitize(displayName);
    }

    private static String sanitize(String value) {
        return value == null ? "" : value.trim();
    }
}
