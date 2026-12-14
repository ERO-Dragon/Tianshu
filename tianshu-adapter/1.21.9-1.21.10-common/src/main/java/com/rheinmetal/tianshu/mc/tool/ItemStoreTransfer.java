package com.rheinmetal.tianshu.mc.tool;

import net.minecraft.world.item.ItemStack;

/** Coordinates a single-slot move so both stores accept the planned count or restore their staged changes. */
final class ItemStoreTransfer {

    private ItemStoreTransfer() {
    }

    static Outcome move(ItemStore sourceStore, int sourceSlot, ItemStore targetStore, int targetSlot, int requested) {
        try (ItemStore.Mutation source = sourceStore.beginMutation();
             ItemStore.Mutation target = targetStore.beginMutation()) {
            ItemStack available = source.stackIn(sourceSlot);
            if (available.isEmpty()) {
                return refused(Refusal.EMPTY_SOURCE);
            }

            ItemStack existing = target.stackIn(targetSlot);
            if (!existing.isEmpty() && !ItemStack.isSameItemSameComponents(existing, available)) {
                return refused(Refusal.DIFFERENT_ITEM);
            }

            ItemStack moving = available.copy();
            int amount = Math.min(requested, available.getCount());
            amount = Math.min(amount, target.slotLimit(targetSlot, moving));
            if (amount <= 0) {
                return refused(Refusal.TARGET_REJECTED);
            }
            moving.setCount(amount);

            if (source.extract(sourceSlot, amount) != amount || target.insert(targetSlot, moving) != amount) {
                return refused(Refusal.STORE_REJECTED);
            }

            source.prepareCommit();
            target.prepareCommit();
            source.commit();
            target.commit();
            source.complete();
            target.complete();
            return new Outcome(moving, amount, null);
        }
    }

    private static Outcome refused(Refusal reason) {
        return new Outcome(ItemStack.EMPTY, 0, reason);
    }

    record Outcome(ItemStack stack, int moved, Refusal refusal) {
        boolean succeeded() {
            return moved > 0;
        }
    }

    enum Refusal {
        EMPTY_SOURCE,
        DIFFERENT_ITEM,
        TARGET_REJECTED,
        STORE_REJECTED
    }
}
