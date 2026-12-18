package com.rheinmetal.tianshu.ia.context;

import com.rheinmetal.tianshu.presence.model.PresenceScreenKind;
import com.rheinmetal.tianshu.presence.model.PresenceContextAvailability;
import com.rheinmetal.tianshu.presence.model.PresenceTargetSnapshot;
import com.rheinmetal.tianshu.presence.payload.PresenceInteractionContextPayload;
import com.rheinmetal.tianshu.protocol.dialogue.context.DialogueContextAvailability;
import com.rheinmetal.tianshu.protocol.dialogue.context.DialogueTargetKind;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class DialogueInteractionContextMapperTest {
    private final DialogueInteractionContextMapper mapper = new DialogueInteractionContextMapper();

    @Test
    void mapsBlockTargetAndPreservesCaptureFailureAndSampleTime() {
        long sampledAtMillis = 1_234L;
        PresenceInteractionContextPayload payload = new PresenceInteractionContextPayload(
                "player",
                "minecraft:overworld",
                "Overworld",
                PresenceScreenKind.NONE,
                "minecraft:iron_pickaxe",
                "Iron Pickaxe",
                List.of("minecraft:iron_helmet"),
                "",
                "",
                "",
                0.0D,
                false,
                false,
                false,
                sampledAtMillis,
                PresenceTargetSnapshot.block("minecraft:stone", "Stone", 2, 64, -3),
                PresenceContextAvailability.CAPTURE_FAILED
        );

        var frame = mapper.toFrame(payload);

        assertEquals(DialogueTargetKind.BLOCK, frame.contextSnapshot().crosshairTarget().kind());
        assertEquals("minecraft:stone", frame.contextSnapshot().crosshairTarget().block().blockId());
        assertEquals(2, frame.contextSnapshot().crosshairTarget().block().x());
        assertEquals(64, frame.contextSnapshot().crosshairTarget().block().y());
        assertEquals(-3, frame.contextSnapshot().crosshairTarget().block().z());
        assertEquals(DialogueContextAvailability.CAPTURE_FAILED, frame.contextSnapshot().availability());
        assertTrue(frame.contextSnapshot().availability().worldAvailable());
        assertEquals(sampledAtMillis, frame.contextSnapshot().sampledAtMillis());
        assertFalse(frame.interactionHints().crosshairHit());
        assertEquals("Stone", frame.displayNames().get("minecraft:stone"));
    }

    @Test
    void distinguishesSuccessfulNoHitFromUnavailableWorld() {
        long sampledAtMillis = 2_345L;
        var noHit = mapper.toFrame(PresenceInteractionContextPayload.empty(
                "player", PresenceContextAvailability.AVAILABLE, sampledAtMillis));
        var unavailable = mapper.toFrame(PresenceInteractionContextPayload.empty(
                "player", PresenceContextAvailability.WORLD_UNAVAILABLE, sampledAtMillis));

        assertEquals(DialogueTargetKind.NONE, noHit.contextSnapshot().crosshairTarget().kind());
        assertEquals(DialogueContextAvailability.AVAILABLE, noHit.contextSnapshot().availability());
        assertEquals(DialogueContextAvailability.WORLD_UNAVAILABLE, unavailable.contextSnapshot().availability());
        assertFalse(unavailable.contextSnapshot().availability().worldAvailable());
    }
}
