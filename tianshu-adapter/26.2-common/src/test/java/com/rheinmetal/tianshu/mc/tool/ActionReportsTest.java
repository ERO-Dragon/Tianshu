package com.rheinmetal.tianshu.mc.tool;

import com.rheinmetal.tianshu.api.entity.ActionOutcome;
import com.rheinmetal.tianshu.api.entity.EntitySlot;
import com.rheinmetal.tianshu.api.game.ActionAttribution;
import com.rheinmetal.tianshu.api.game.ActionReport;
import com.rheinmetal.tianshu.api.game.ActionSubject;
import com.rheinmetal.tianshu.api.game.InventoryEntry;
import com.rheinmetal.tianshu.api.game.ItemInspectResult;
import com.rheinmetal.tianshu.api.game.ItemSlot;
import com.rheinmetal.tianshu.mc.tool.ActionReports.Capture;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ActionReportsTest {
    private static final String PLANKS = "minecraft:oak_planks";
    private static final String PICKAXE = "minecraft:iron_pickaxe";

    @Test
    void placingFromStorageOnlyConsumesOnePlankAfterMovingTheStackToTheHotbar() {
        Capture before = inventory(new InventoryEntry(ItemSlot.of(9), PLANKS, 16));
        Capture after = inventory(new InventoryEntry(ItemSlot.of(0), PLANKS, 15));
        ActionReport report = compare(before, after).exact();

        assertEquals(ActionAttribution.EXACT, report.attribution());
        assertTrue(report.changed());
        assertTrue(report.gained().isEmpty());
        assertEquals(List.of(new InventoryEntry(ItemSlot.of(9), PLANKS, 1)), report.lost());
    }

    @Test
    void movingAnOffhandStackIntoTwoExistingStacksChangesSlotsButPreservesTotals() {
        Capture equipped = inventory(new InventoryEntry(ItemSlot.of(EntitySlot.OFF_HAND), PLANKS, 8),
                new InventoryEntry(ItemSlot.of(1), PLANKS, 60), new InventoryEntry(ItemSlot.of(2), PLANKS, 60));
        Capture stored = inventory(new InventoryEntry(ItemSlot.of(1), PLANKS, 64),
                new InventoryEntry(ItemSlot.of(2), PLANKS, 64));

        for (ActionReport report : List.of(compare(equipped, stored), compare(stored, equipped))) {
            assertTrue(report.changed());
            assertTrue(report.gained().isEmpty());
            assertTrue(report.lost().isEmpty());
        }
    }

    @Test
    void replacingAStackRecordsBothItemsAtTheSameSlot() {
        InventoryEntry tool = new InventoryEntry(ItemSlot.of(0), PICKAXE, 1);
        InventoryEntry wood = new InventoryEntry(ItemSlot.of(0), PLANKS, 4);
        ActionReport report = compare(inventory(tool), inventory(wood));

        assertEquals(List.of(tool), report.lost());
        assertEquals(List.of(wood), report.gained());
    }

    @Test
    void missingObservationCannotBePromotedToAnExactEmptyInventory() {
        InventoryEntry wood = new InventoryEntry(ItemSlot.of(0), PLANKS, 4);
        Capture available = inventory(wood);
        Capture missing = ActionReports.capture(null, null);

        for (ActionReport report : List.of(compare(available, missing), compare(missing, available))) {
            assertEquals(ActionAttribution.UNKNOWN, report.exact().attribution());
            assertFalse(report.changed());
            assertTrue(report.gained().isEmpty());
            assertTrue(report.lost().isEmpty());
        }
        assertEquals(List.of(wood), compare(available, inventory()).lost());
        assertEquals(List.of(wood), compare(inventory(), available).gained());
    }

    @Test
    void aSuccessfulActionWithTheSameHeldItemIsUnchangedUntilDurabilityChanges() {
        Capture before = holdingPickaxe(10);
        assertFalse(compare(before, holdingPickaxe(10)).exact().changed());

        ActionReport worn = compare(before, holdingPickaxe(11));
        assertTrue(worn.changed());
        assertEquals(11, worn.held().damage());
        assertTrue(worn.gained().isEmpty());
        assertTrue(worn.lost().isEmpty());
    }

    private static Capture inventory(InventoryEntry... entries) {
        Map<ItemSlot, InventoryEntry> contents = new LinkedHashMap<>();
        for (InventoryEntry entry : entries) {
            contents.put(entry.at(), entry);
        }
        return new Capture(null, contents, null);
    }

    private static Capture holdingPickaxe(int damage) {
        ItemSlot slot = ItemSlot.of(0);
        ItemInspectResult held = new ItemInspectResult(slot, PICKAXE, 1, 1, true, damage, 250,
                250 - damage, "", List.of(), List.of(), "");
        return new Capture(null, Map.of(slot, new InventoryEntry(slot, PICKAXE, 1)), held);
    }

    private static ActionReport compare(Capture before, Capture after) {
        return ActionReports.of(ActionSubject.BODY, ActionOutcome.DONE, "", before, after, List.of());
    }
}
