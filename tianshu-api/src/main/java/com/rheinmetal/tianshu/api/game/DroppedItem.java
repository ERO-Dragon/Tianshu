package com.rheinmetal.tianshu.api.game;

/**
 * One stack that ended up on the ground because of an action.
 *
 * <p>Separate from {@link InventoryEntry} because it has no slot: a dropped stack is in the world, and whether it lands in
 * the inventory is a later event. Reporting it is what lets a caller tell "the block is gone and the log is on the
 * ground" from "the block is gone and the log is in my pack".</p>
 */
public record DroppedItem(String itemId, int count) {

    public DroppedItem {
        itemId = itemId == null ? "" : itemId;
    }
}
