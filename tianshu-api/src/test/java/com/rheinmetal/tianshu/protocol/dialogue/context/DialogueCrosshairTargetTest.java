package com.rheinmetal.tianshu.protocol.dialogue.context;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DialogueCrosshairTargetTest {
    @Test
    void unidentifiedPlatformHitsRemainRepresentable() {
        DialogueCrosshairTarget block = DialogueCrosshairTarget.block(new DialogueBlockRef("", "", 4, 70, -2));
        DialogueCrosshairTarget entity = DialogueCrosshairTarget.entity(new DialogueEntityRef("", "", "", 2.0D, false));

        assertEquals(DialogueTargetKind.BLOCK, block.kind());
        assertEquals(4, block.block().x());
        assertEquals(DialogueTargetKind.ENTITY, entity.kind());
        assertTrue(entity.entity().crosshairTarget());
    }
}
