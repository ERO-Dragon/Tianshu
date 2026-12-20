package com.rheinmetal.tianshu.mc.tool;

import net.minecraft.world.item.ItemStack;

/**
 * Settles one slot-to-slot move through the rollback-capable mutation API.
 *
 * <p>The count that moves is not the requested count. A store may hand over less than asked — a machine that
 * dispenses in pairs is exactly why the rule exists — and the target may accept less than the source offers. 26.1's
 * contract is that a move commits the amount <em>both</em> sides accepted, and it refuses outright when the source
 * cannot repeat the exact debit the target was promised: a partial debit must never be booked as a smaller move.
 * Stores with a native transaction override {@link ItemStore#transfer} and apply the same rule natively (the NeoForge
 * handler goes through {@code ResourceHandlerUtil.move}).</p>
 *
 * <p>Asking the source how much it would give runs in a mutation that is closed without committing, so the probe
 * leaves the store untouched. The real transaction then inserts first, because only the target knows what it
 * accepts, and debits exactly that amount; anything else means the two sides disagree and nothing is committed.</p>
 */
final class ItemStoreTransfer {

    private ItemStoreTransfer() {
    }

    static int move(ItemStore sourceStore, int sourceSlot, ItemStore targetStore, int targetSlot, ItemStack offered) {
        if (offered.isEmpty()) {
            return 0;
        }
        int available;
        try (ItemStore.Mutation probe = sourceStore.beginMutation()) {
            available = Math.min(offered.getCount(), probe.extract(sourceSlot, offered.getCount()));
        }
        if (available <= 0) {
            return 0;
        }
        ItemStack moving = offered.copyWithCount(available);

        try (ItemStore.Mutation source = sourceStore.beginMutation();
             ItemStore.Mutation target = targetStore.beginMutation()) {
            int inserted = target.insert(targetSlot, moving);
            if (inserted <= 0) {
                return 0;
            }
            // The debit must match what the target accepted to the item. A source that gives a different count has
            // made a partial shipment of its own, which is not what the target was promised.
            if (source.extract(sourceSlot, inserted) != inserted) {
                return 0;
            }
            source.prepareCommit();
            target.prepareCommit();
            source.commit();
            target.commit();
            source.complete();
            target.complete();
            return inserted;
        }
    }
}
