package com.rheinmetal.tianshu.mc.tool;

import com.rheinmetal.tianshu.api.game.ContainerTransferRequest;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;

/** Checks the requested slots once, then lets the block store enlist both sides in one transfer. */
final class ItemStoreTransfer {

    private ItemStoreTransfer() {
    }

    static Outcome move(Container inventory, ItemStore block, ContainerTransferRequest request) {
        ItemStack actorStack = inventory.getItem(request.playerSlot());
        ItemStack blockStack = block.stackIn(request.containerSlot());
        ItemStack source = request.toPlayer() ? blockStack : actorStack;
        ItemStack target = request.toPlayer() ? actorStack : blockStack;
        if (source.isEmpty()) {
            return refused(Refusal.EMPTY_SOURCE);
        }
        if (!target.isEmpty() && !ItemStack.isSameItemSameComponents(target, source)) {
            return refused(Refusal.DIFFERENT_ITEM);
        }

        int requested = Math.min(request.count(), source.getCount());
        if (requested <= 0) {
            return refused(Refusal.STORE_REJECTED);
        }
        ItemStack offered = source.copyWithCount(requested);
        int space = request.toPlayer()
                ? new ContainerStore(inventory).slotLimit(request.playerSlot(), offered)
                : block.slotLimit(request.containerSlot(), offered);
        if (space <= 0) {
            return refused(Refusal.TARGET_REJECTED);
        }
        offered.setCount(Math.min(requested, space));
        int moved = block.transfer(inventory, request, offered);
        if (moved <= 0) {
            return refused(Refusal.STORE_REJECTED);
        }
        return new Outcome(offered.copyWithCount(moved), moved, null);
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
