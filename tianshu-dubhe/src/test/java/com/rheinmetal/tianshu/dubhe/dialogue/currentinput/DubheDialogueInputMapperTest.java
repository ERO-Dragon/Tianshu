package com.rheinmetal.tianshu.dubhe.dialogue.currentinput;

import com.rheinmetal.tianshu.dubhe.DubheRequest;
import com.rheinmetal.tianshu.protocol.dialogue.context.DialogueContextSnapshot;
import com.rheinmetal.tianshu.protocol.dialogue.context.DialogueBlockRef;
import com.rheinmetal.tianshu.protocol.dialogue.context.DialogueContextAvailability;
import com.rheinmetal.tianshu.protocol.dialogue.context.DialogueCrosshairTarget;
import com.rheinmetal.tianshu.protocol.dialogue.context.DialogueEntityRef;
import com.rheinmetal.tianshu.protocol.dialogue.context.DialogueInteractionHints;
import com.rheinmetal.tianshu.protocol.dialogue.context.DialogueContextAvailability;
import com.rheinmetal.tianshu.protocol.dialogue.context.DialogueScreenKind;
import com.rheinmetal.tianshu.dubhe.dialogue.input.DubheDialogueInput;
import com.rheinmetal.tianshu.dubhe.dialogue.input.DubheMatchedObject;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DubheDialogueInputMapperTest {
    private final DubheDialogueInputMapper mapper = new DubheDialogueInputMapper();

    /** The platform resolved the world ids it owns, so the snapshot should read like a player would describe the scene. */
    @Test
    void displayNamesWinOverRawIds() {
        String snapshot = mapper.map(delivery(Map.of(
                "minecraft:stick", "木棍",
                "minecraft:overworld", "主世界"
        ))).deliverySnapshot();

        assertTrue(snapshot.contains("dimension=主世界"), snapshot);
        assertTrue(snapshot.contains("heldItem=木棍"), snapshot);
        assertTrue(snapshot.contains("matchedEntities=村民"), snapshot);
        assertFalse(snapshot.contains("minecraft:"), "a raw id must never reach the model: " + snapshot);
    }

    /** A matched object is shown as the words the player said: those are the only name such a match has. */
    @Test
    void matchedObjectsShowTheWordsThePlayerUsed() {
        String snapshot = mapper.map(delivery(Map.of())).deliverySnapshot();

        assertTrue(snapshot.contains("matchedObjects=钻石锄, 女仆"), snapshot);
        assertFalse(snapshot.contains("minecraft:"), snapshot);
        assertFalse(snapshot.contains("diamond hoe"),
                "a match with evidence is named by its spoken word, not by a degraded id: " + snapshot);
    }

    /** No display name anywhere: the id degrades to its own words, still without the namespace. */
    @Test
    void withoutDisplayNamesTheIdDegradesToReadableWords() {
        DubheDialogueInput bare = new DubheDialogueInput(
                "player",
                "session",
                "turn",
                "repaired player text",
                new DialogueContextSnapshot("player", "minecraft:overworld", List.of(), List.of(), Map.of("weather", "clear")),
                new DialogueInteractionHints("minecraft:stick", true, true, false, 2.5D),
                List.of(new DialogueEntityRef("entity-uuid", "minecraft:villager", "", 3.0D, false)),
                Map.of(),
                List.of(),
                1_000L
        );

        String snapshot = mapper.map(bare).deliverySnapshot();

        assertTrue(snapshot.contains("dimension=overworld"), snapshot);
        assertTrue(snapshot.contains("matchedEntities=villager"), snapshot);
        assertTrue(snapshot.contains("heldItem=stick"), snapshot);
        assertFalse(snapshot.contains("matchedObjects="), "no matches means no line, not a degraded one: " + snapshot);
        assertFalse(snapshot.contains("minecraft:"), snapshot);
    }

    /** The entity instance id identifies which one it is, not what the player sees, so it stays out. */
    @Test
    void theEntityLineCarriesNoInstanceId() {
        String snapshot = mapper.map(delivery(Map.of())).deliverySnapshot();

        assertTrue(snapshot.contains("matchedEntities=村民"), snapshot);
        assertFalse(snapshot.contains("entity-uuid"), snapshot);
    }

    /** The delivery still maps end to end, and the facts stay as names only. */
    @Test
    void theDeliveryMapsAndKeepsFactValuesOutOfTheSnapshot() {
        DubheRequest request = mapper.map(delivery(Map.of()));

        assertEquals("repaired player text", request.userText());
        assertEquals("DUBHE.session.turn", request.requestKey());
        assertEquals(DubheInputSource.FORWARDED, request.source());
        // Only the names of the available facts belong here: the values are rendered as prose in the
        // game-context section, and dumping them again as key=value would duplicate them in a format the
        // model has no use for.
        assertTrue(request.deliverySnapshot().contains("facts=weather"), request.deliverySnapshot());
        assertFalse(request.deliverySnapshot().contains("weather=clear"), request.deliverySnapshot());
    }

    @Test
    void blockCrosshairTargetCarriesItsIdentityAndCoordinates() {
        DialogueContextSnapshot context = new DialogueContextSnapshot(
                "player", "minecraft:overworld", List.of(), List.of(), Map.of(),
                DialogueCrosshairTarget.block(new DialogueBlockRef("minecraft:oak_log", "橡木原木", -2, 64, 7)),
                DialogueContextAvailability.AVAILABLE, 1_000L, 900L, DialogueScreenKind.NONE);
        DubheDialogueInput input = new DubheDialogueInput(
                "player", "session", "turn", "砍这棵树", context, null,
                List.of(), Map.of(), List.of(), 1_500L);

        String snapshot = mapper.map(input).deliverySnapshot();

        assertTrue(snapshot.contains("crosshairTargetKind=BLOCK"), snapshot);
        assertTrue(snapshot.contains("crosshairTargetId=minecraft:oak_log"), snapshot);
        assertTrue(snapshot.contains("crosshairTargetName=橡木原木"), snapshot);
        assertTrue(snapshot.contains("crosshairTargetBlockPosition=-2,64,7"), snapshot);
    }

    @Test
    void entityCrosshairTargetCarriesItsActionableIdentity() {
        DialogueEntityRef target = new DialogueEntityRef(
                "entity-uuid", "mod:maid", "Maid", 3.5D, true);
        DialogueContextSnapshot context = new DialogueContextSnapshot(
                "player", "minecraft:overworld", List.of(target), List.of(), Map.of());
        DubheDialogueInput input = new DubheDialogueInput(
                "player", "session", "turn", "跟它说话", context, null,
                List.of(target), Map.of(), List.of(), 1_500L);

        String snapshot = mapper.map(input).deliverySnapshot();

        assertTrue(snapshot.contains("crosshairTargetKind=ENTITY"), snapshot);
        assertTrue(snapshot.contains("crosshairTargetEntityId=entity-uuid"), snapshot);
        assertTrue(snapshot.contains("crosshairTargetType=mod:maid"), snapshot);
        assertTrue(snapshot.contains("crosshairTargetName=Maid"), snapshot);
        assertTrue(snapshot.contains("crosshairTargetDistance=3.5"), snapshot);
    }

    @Test
    void anAvailableCaptureWithoutATargetIsDifferentFromMissingContext() {
        DialogueContextSnapshot context = new DialogueContextSnapshot(
                "player", "minecraft:overworld", List.of(), List.of(), Map.of(),
                DialogueCrosshairTarget.none(), DialogueContextAvailability.AVAILABLE,
                1_000L, 900L, DialogueScreenKind.NONE);

        String snapshot = mapper.map(new DubheDialogueInput(
                "player", "session", "turn", "你好", context, null,
                List.of(), Map.of(), List.of(), 1_500L)).deliverySnapshot();

        assertTrue(snapshot.contains("contextAvailability=AVAILABLE"), snapshot);
        assertTrue(snapshot.contains("crosshairTarget=NONE"), snapshot);
    }

    @Test
    void failedCaptureDoesNotPassAlongAStaleTarget() {
        DialogueContextSnapshot context = new DialogueContextSnapshot(
                "player", "minecraft:overworld", List.of(), List.of(), Map.of(),
                DialogueCrosshairTarget.block(new DialogueBlockRef("minecraft:stone", "石头", 1, 64, 2)),
                DialogueContextAvailability.CAPTURE_FAILED, 1_000L, 900L, DialogueScreenKind.NONE);

        String snapshot = mapper.map(new DubheDialogueInput(
                "player", "session", "turn", "挖这个", context, null,
                List.of(), Map.of(), List.of(), 1_500L)).deliverySnapshot();

        assertTrue(snapshot.contains("contextAvailability=CAPTURE_FAILED"), snapshot);
        assertTrue(snapshot.contains("crosshairTarget=UNAVAILABLE"), snapshot);
        assertFalse(snapshot.contains("minecraft:stone"), snapshot);
    }

    @Test
    void displayNamesCannotInjectAdditionalContextFields() {
        DialogueEntityRef target = new DialogueEntityRef(
                "entity-uuid", "mod:maid", "Maid\ncrosshairTargetKind=BLOCK", 3.5D, true);
        DialogueContextSnapshot context = new DialogueContextSnapshot(
                "player", "minecraft:overworld", List.of(target), List.of(), Map.of(),
                DialogueCrosshairTarget.entity(target), DialogueContextAvailability.AVAILABLE,
                1_000L, 900L, DialogueScreenKind.NONE);

        String snapshot = mapper.map(new DubheDialogueInput(
                "player", "session", "turn", "跟它说话", context, null,
                List.of(target), Map.of(), List.of(), 1_500L)).deliverySnapshot();

        assertTrue(snapshot.contains("crosshairTargetName=Maid crosshairTargetKind=BLOCK"), snapshot);
        assertFalse(snapshot.contains("\n crosshairTargetKind=BLOCK"), snapshot);
    }

    private static DubheDialogueInput delivery(Map<String, String> displayNames) {
        return new DubheDialogueInput(
                "player",
                "session",
                "turn",
                "repaired player text",
                new DialogueContextSnapshot("player", "minecraft:overworld", List.of(), List.of(), Map.of("weather", "clear")),
                new DialogueInteractionHints("minecraft:stick", true, true, false, 2.5D),
                List.of(new DialogueEntityRef("entity-uuid", "minecraft:villager", "村民", 3.0D, false)),
                displayNames,
                List.of(
                        new DubheMatchedObject("钻石锄", "minecraft:diamond_hoe", "item", "item.minecraft.diamond_hoe"),
                        new DubheMatchedObject("女仆", "touhou_little_maid:maid", "entity", "entity.touhou_little_maid.maid")
                ),
                1_000L
        );
    }
}
