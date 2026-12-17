package com.rheinmetal.tianshu.api.game;

import java.util.List;

/**
 * What an actor carries and wears, in the parts a caller asks about separately.
 *
 * <p>The three lists are one shape because a caller reasons about them differently: the hotbar is what can be used
 * without opening anything, the backpack is storage, and the equipment is worn. A flat list of slot numbers made the
 * caller reconstruct which is which from the game's internal layout — and for a body the worn items were not in that
 * list at all.</p>
 *
 * <p>Only occupied slots appear. An empty equipment position is absent rather than a stack of zero: "no chestplate" and
 * "a chestplate with nothing in it" are different facts, and the second one does not exist.</p>
 *
 * @param activeSlot the carried-slot index the body is holding, or {@code -1} when it holds nothing; the main hand is
 *                   this pointer, not a fourth position, and what it points at may sit in either carried list
 * @param hotbar     carried hotbar slots, by index
 * @param backpack   carried storage slots, by index
 * @param equipment  worn and off-hand items, by equipment position
 */
public record InventorySnapshot(
        int activeSlot,
        List<InventoryEntry> hotbar,
        List<InventoryEntry> backpack,
        List<InventoryEntry> equipment) {

    public InventorySnapshot {
        if (activeSlot < -1) {
            throw new IllegalArgumentException("activeSlot is a hotbar index or -1, got: " + activeSlot);
        }
        hotbar = hotbar == null ? List.of() : List.copyOf(hotbar);
        backpack = backpack == null ? List.of() : List.copyOf(backpack);
        equipment = equipment == null ? List.of() : List.copyOf(equipment);
    }

    /** True when the body holds nothing: no active slot, or one that points at an empty one. */
    public boolean emptyHanded() {
        return mainHand().isEmpty();
    }

    /**
     * The stack the main hand points at, or empty when there is nothing in it.
     *
     * <p>The pointer is a container index, so what it holds may be in either carried list — a body told to hold slot 12
     * holds an item from its backpack. Looking only at the hotbar reported an empty hand while the body was mining with
     * that very pickaxe.</p>
     */
    public java.util.Optional<InventoryEntry> mainHand() {
        if (activeSlot < 0) {
            return java.util.Optional.empty();
        }
        for (InventoryEntry entry : hotbar) {
            if (entry.index() == activeSlot) {
                return java.util.Optional.of(entry);
            }
        }
        for (InventoryEntry entry : backpack) {
            if (entry.index() == activeSlot) {
                return java.util.Optional.of(entry);
            }
        }
        return java.util.Optional.empty();
    }
}
