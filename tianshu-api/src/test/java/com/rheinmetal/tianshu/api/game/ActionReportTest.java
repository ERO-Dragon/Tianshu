package com.rheinmetal.tianshu.api.game;

import com.rheinmetal.tianshu.api.entity.ActionOutcome;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What an action report says, and what it refuses to say.
 *
 * <p>Two properties carry the whole feature: a report with no difference must read as "nothing changed", and a report of
 * one subject must not borrow another's facts. Both are cheap to hold here and expensive to discover in a model's
 * reasoning.</p>
 */
class ActionReportTest {

    @Test
    void anEmptyReportSaysNothingChanged() {
        ActionReport report = new ActionReport(null, null, null, null, null, null, null, null, null, null);

        assertEquals(ActionSubject.BODY, report.subject());
        assertEquals(ActionOutcome.NO_EFFECT, report.outcome());
        assertEquals("", report.detail());
        assertTrue(report.gained().isEmpty());
        assertTrue(report.blocks().isEmpty());
        assertFalse(report.changed());
    }

    @Test
    void aBlockThatBecameAirIsAChangeAndABlockThatDidNotIsNot() {
        BlockChange broken = new BlockChange(1, 64, 2, "minecraft:oak_log", "minecraft:air");
        BlockChange untouched = new BlockChange(1, 64, 2, "minecraft:stone", "minecraft:stone");

        assertTrue(broken.changed());
        assertTrue(broken.becameAir());
        assertFalse(untouched.changed());
        assertFalse(untouched.becameAir());

        ActionReport report = new ActionReport(ActionSubject.BODY, ActionOutcome.DONE, null, "broke", null,
                List.of(), List.of(), List.of(), List.of(broken), null);
        assertTrue(report.changed());
    }

    /** A stack on the ground is not a stack in the pack, and the report says which it saw. */
    @Test
    void aDropIsReportedWithoutPretendingItWasCollected() {
        ActionReport report = new ActionReport(ActionSubject.BODY, ActionOutcome.DONE, null, "broke", null,
                List.of(), List.of(), List.of(new DroppedItem("minecraft:oak_log", 1)),
                List.of(new BlockChange(0, 64, 0, "minecraft:oak_log", "minecraft:air")), null);

        assertTrue(report.drops().size() == 1);
        assertTrue(report.gained().isEmpty());
        assertTrue(report.changed());
    }

    @Test
    void onlyTheBodysOwnSlotsAppearInTheDelta() {
        InventoryEntry entry = new InventoryEntry(ItemSlot.of(9), "minecraft:oak_log", 3);
        ActionReport report = new ActionReport(ActionSubject.BODY, ActionOutcome.DONE, null, "picked up", null,
                List.of(entry), List.of(), List.of(), List.of(), null);

        assertEquals(ItemSlot.of(9), report.gained().get(0).at());
        assertEquals(3, report.gained().get(0).count());
    }

    @Test
    void missingObservationsStayUnknownEvenOnSuccess() {
        ActionReport done = ActionReport.of(ActionSubject.BODY, ActionOutcome.DONE, "walked");
        assertEquals(ActionAttribution.UNKNOWN, done.exact().attribution());
        assertFalse(done.changed());
    }

    @Test
    void aHeldItemDoesNotProveTheActionChangedIt() {
        ItemInspectResult held = new ItemInspectResult(ItemSlot.of(0), "minecraft:iron_pickaxe",
                1, 1, true, 10, 250, 240, "", List.of(), List.of(), "read");
        ActionReport idle = new ActionReport(ActionSubject.BODY, ActionOutcome.NO_EFFECT, ActionAttribution.EXACT,
                "", null, List.of(), List.of(), List.of(), List.of(), held);
        assertFalse(idle.changed());
    }
}
