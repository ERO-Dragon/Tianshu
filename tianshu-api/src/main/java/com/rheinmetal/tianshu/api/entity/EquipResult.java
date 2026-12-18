package com.rheinmetal.tianshu.api.entity;

/**
 * What a body slot now holds; an empty {@code itemId} with count zero means the slot is empty.
 */
public record EquipResult(EntitySlot target, int inventorySlot, String itemId, int count,
                          com.rheinmetal.tianshu.api.game.ActionReport report) {

    public EquipResult(EntitySlot target, int inventorySlot, String itemId, int count) {
        this(target, inventorySlot, itemId, count, null);
    }

    public EquipResult withReport(com.rheinmetal.tianshu.api.game.ActionReport report) {
        return new EquipResult(target, inventorySlot, itemId, count, report);
    }

    public EquipResult {
        if (target == null) {
            throw new IllegalArgumentException("target is required");
        }
        if (itemId == null) {
            throw new IllegalArgumentException("itemId is required");
        }
        if (count < 0) {
            throw new IllegalArgumentException("count must not be negative");
        }
    }
}
