package com.rheinmetal.tianshu.mc.tool;

import com.rheinmetal.tianshu.api.game.ContainerTransferRequest;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;

/**
 * A vanilla {@link Container} seen as an {@link ItemStore}.
 *
 * <p>This is the fallback, not the only case: it covers vanilla blocks and every modded one that chose the vanilla
 * contract, which is what the tools used to be limited to.</p>
 */
public final class ContainerStore implements ItemStore {

    private final Container container;

    public ContainerStore(Container container) {
        this.container = container;
    }

    @Override
    public int size() {
        return container.getContainerSize();
    }

    @Override
    public ItemStack stackIn(int slot) {
        return slot < 0 || slot >= size() ? ItemStack.EMPTY : container.getItem(slot);
    }

    @Override
    public int slotLimit(int slot, ItemStack stack) {
        if (slot < 0 || slot >= size() || !container.canPlaceItem(slot, stack)) {
            return 0;
        }
        ItemStack existing = container.getItem(slot);
        if (!existing.isEmpty() && !ItemStack.isSameItemSameComponents(existing, stack)) {
            return 0;
        }
        return Math.max(0, container.getMaxStackSize(stack) - existing.getCount());
    }

    @Override
    public int transfer(Container inventory, ContainerTransferRequest request, ItemStack offered) {
        if (container == inventory && request.containerSlot() == request.playerSlot()) {
            return 0;
        }
        try (Slot block = new Slot(container, request.containerSlot());
             Slot actor = new Slot(inventory, request.playerSlot())) {
            Slot source = request.toPlayer() ? block : actor;
            Slot target = request.toPlayer() ? actor : block;
            int amount = offered.getCount();
            if (amount <= 0 || !source.container.canTakeItem(target.container, source.index, source.before.copy())) {
                return 0;
            }

            ItemStack removed = source.container.removeItem(source.index, amount);
            int moved = removed.getCount();
            if (moved <= 0 || moved > amount || !ItemStack.isSameItemSameComponents(removed, offered)) {
                return 0;
            }
            ItemStack updated = offered.copyWithCount(target.before.getCount() + moved);
            target.container.setItem(target.index, updated.copy());
            source.container.setChanged();
            target.container.setChanged();

            // Modded containers can silently clamp or refuse a write. Check both slots after notifications.
            if (!source.matches(source.before.copyWithCount(source.before.getCount() - moved))
                    || !target.matches(updated)) {
                return 0;
            }
            source.committed = true;
            target.committed = true;
            return moved;
        }
    }

    /** Vanilla containers lack transactions. Keep a snapshot of each touched slot until both writes agree. */
    private static final class Slot implements AutoCloseable {
        private final Container container;
        private final int index;
        private final ItemStack before;
        private boolean committed;

        Slot(Container container, int index) {
            this.container = container;
            this.index = index;
            this.before = container.getItem(index).copy();
        }

        boolean matches(ItemStack expected) {
            return ItemStack.matches(container.getItem(index), expected);
        }

        @Override
        public void close() {
            if (!committed && !matches(before)) {
                container.setItem(index, before.copy());
                container.setChanged();
                if (!matches(before)) {
                    throw new IllegalStateException("container refused to restore slot " + index);
                }
            }
        }
    }
}
