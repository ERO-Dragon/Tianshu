package com.rheinmetal.tianshu.api.game;

import com.rheinmetal.tianshu.api.entity.EntitySlot;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What a read says about the main hand, and which names an item may be addressed by.
 *
 * <p>Both halves are decisions the model makes from one read, and both had a way to be wrong without failing: a pointer
 * that could only see the hotbar reported an empty hand while the body mined with a pickaxe from its backpack, and a
 * second name for the main hand let a read disagree with the action that was running.</p>
 */
class InventoryReadShapeTest {

    private static InventoryEntry carried(int slot, String itemId, int count) {
        return new InventoryEntry(ItemSlot.of(slot), itemId, count);
    }

    @Test
    void theMainHandIsWhateverTheActiveSlotPointsAt() {
        InventorySnapshot read = new InventorySnapshot(2,
                List.of(carried(2, "minecraft:iron_pickaxe", 1)),
                List.of(carried(12, "minecraft:iron_axe", 1)),
                List.of());

        assertEquals("minecraft:iron_pickaxe", read.mainHand().orElseThrow().itemId());
        assertFalse(read.emptyHanded());
    }

    /**
     * The pointer is a container index, so a body holding slot 12 holds an item that lives in its backpack. Looking only
     * at the hotbar answered "nothing in hand" for a body that was mining with that very axe.
     */
    @Test
    void theMainHandCanPointIntoTheBackpack() {
        InventorySnapshot read = new InventorySnapshot(12,
                List.of(carried(0, "minecraft:torch", 3)),
                List.of(carried(12, "minecraft:iron_axe", 1)),
                List.of());

        assertEquals("minecraft:iron_axe", read.mainHand().orElseThrow().itemId());
    }

    @Test
    void anEmptyHandIsAnEmptyHandInBothShapes() {
        InventorySnapshot noPointer = new InventorySnapshot(-1, List.of(), List.of(), List.of());
        InventorySnapshot emptySlot = new InventorySnapshot(4,
                List.of(carried(0, "minecraft:torch", 3)), List.of(), List.of());

        // Selecting a slot that happens to be empty is holding nothing, not holding something.
        assertTrue(noPointer.emptyHanded());
        assertTrue(emptySlot.emptyHanded());
        assertTrue(emptySlot.mainHand().isEmpty());
    }

    @Test
    void theMainHandIsNotAnEquipmentPosition() {
        // Two names for one thing is how a read ends up reporting a different item than the action uses.
        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> ItemSlot.of(EntitySlot.MAIN_HAND));
        assertTrue(refused.getMessage().contains("active slot"), refused.getMessage());
        assertThrows(IllegalArgumentException.class, () -> ItemSlot.of(null, "main"));
    }

    @Test
    void anItemIsAddressedByExactlyOneName() {
        assertEquals(ItemSlot.of(3), ItemSlot.of(3, null));
        assertEquals(ItemSlot.of(EntitySlot.CHEST), ItemSlot.of(null, "chest"));
        assertThrows(IllegalArgumentException.class, () -> ItemSlot.of(3, "chest"));
        assertThrows(IllegalArgumentException.class, () -> ItemSlot.of(null, " "));
        // A misspelled position is a malformed request, not an empty slot somewhere nobody meant.
        assertThrows(IllegalArgumentException.class, () -> ItemSlot.of(null, "shoulders"));
    }

    @Test
    void wornItemsAreReportedByPosition() {
        InventorySnapshot read = new InventorySnapshot(-1, List.of(), List.of(),
                List.of(new InventoryEntry(ItemSlot.of(EntitySlot.HEAD), "minecraft:iron_helmet", 1)));

        assertTrue(read.equipment().get(0).at().equipped());
        assertEquals("head", read.equipment().get(0).at().equip());
        assertTrue(read.equipment().get(0).at().position().isPresent());
    }

    /**
     * What a schema advertises is what a caller will send, so the advertised positions have to be exactly the accepted
     * ones — offering {@code main} while refusing it is how a model learns a name that never works.
     */
    @Test
    void theAdvertisedPositionsAreTheReadableOnes() {
        String advertised = ItemSlot.readablePositions();

        assertFalse(advertised.contains(EntitySlot.MAIN_HAND.wireName()), advertised);
        for (EntitySlot position : EntitySlot.values()) {
            if (position != EntitySlot.MAIN_HAND) {
                assertTrue(advertised.contains(position.wireName()), position + " is not advertised: " + advertised);
            }
        }
    }
}
