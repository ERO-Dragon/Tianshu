package com.rheinmetal.tianshu.api.game;

/**
 * One occupied slot: where it is, what it holds and how many.
 *
 * @param at     the container index or the equipment position; see {@link ItemSlot}
 * @param itemId the item id in that slot
 * @param count  the stack size
 */
public record InventoryEntry(ItemSlot at, String itemId, int count) {

    public InventoryEntry {
        if (at == null) {
            throw new IllegalArgumentException("an inventory entry needs the slot it is in");
        }
        itemId = itemId == null ? "" : itemId;
        if (count <= 0) {
            throw new IllegalArgumentException("an inventory entry holds at least one item: " + count);
        }
    }

    /** The container index, for entries that are carried rather than worn. */
    public int index() {
        return at.index() == null ? -1 : at.index();
    }

}
