package com.rheinmetal.tianshu.neoforge.integration;

import com.rheinmetal.tianshu.api.game.ContainerTransferRequest;
import com.rheinmetal.tianshu.mc.tool.ItemStore;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.IItemHandlerModifiable;
import net.neoforged.neoforge.items.wrapper.InvWrapper;

/**
 * A NeoForge {@link IItemHandler} seen as an {@link ItemStore}.
 *
 * <p>{@code IItemHandler} is slot-addressed by contract, which is why this mapping is faithful: slot {@code n} here is
 * slot {@code n} of the machine. The insert and extract calls are delegated rather than reimplemented, so a machine that
 * refuses an item for its own reasons keeps refusing it.</p>
 */
public final class NeoForgeItemStore implements ItemStore {

    private final IItemHandler handler;

    public NeoForgeItemStore(IItemHandler handler) {
        this.handler = handler;
    }

    @Override
    public int size() {
        return handler.getSlots();
    }

    @Override
    public ItemStack stackIn(int slot) {
        return slot < 0 || slot >= size() ? ItemStack.EMPTY : handler.getStackInSlot(slot);
    }

    @Override
    public int transfer(Container inventory, ContainerTransferRequest request, ItemStack offered) {
        // The legacy handler API has no transaction. Reserve the reversible actor slot first so a
        // one-way machine never has to undo a normal refusal or a smaller-than-simulated transfer.
        try (Slot actor = new Slot(new InvWrapper(inventory), request.playerSlot(), request.toPlayer());
             Slot machine = new Slot(handler, request.containerSlot(), !request.toPlayer())) {
            int capacity = actor.move(offered, true);
            int planned = machine.move(offered.copyWithCount(capacity), true);
            if (planned == 0 || actor.move(offered.copyWithCount(planned), false) != planned
                    || !actor.matches(offered, planned)) {
                return 0;
            }

            int moved = machine.move(offered.copyWithCount(planned), false);
            if (moved == 0) {
                return 0;
            }
            if (moved < planned) {
                inventory.setItem(request.playerSlot(), actor.expected(offered, moved));
                inventory.setChanged();
            }
            if (!actor.matches(offered, moved) || !machine.matches(offered, moved)) {
                return 0;
            }
            actor.committed = true;
            machine.committed = true;
            return moved;
        }
    }

    private static final class Slot implements AutoCloseable {
        private final IItemHandler handler;
        private final int index;
        private final boolean inserting;
        private final ItemStack before;
        private boolean committed;

        Slot(IItemHandler handler, int index, boolean inserting) {
            this.handler = handler;
            this.index = index;
            this.inserting = inserting;
            this.before = handler.getStackInSlot(index).copy();
        }

        int move(ItemStack stack, boolean simulate) {
            if (stack.isEmpty()) {
                return 0;
            }
            int count = stack.getCount();
            ItemStack result = inserting
                    ? handler.insertItem(index, stack.copy(), simulate)
                    : handler.extractItem(index, count, simulate);
            if (result == null || result.getCount() > count
                    || !result.isEmpty() && !ItemStack.isSameItemSameComponents(result, stack)) {
                return 0;
            }
            return inserting ? count - result.getCount() : result.getCount();
        }

        ItemStack expected(ItemStack stack, int amount) {
            return stack.copyWithCount(before.getCount() + (inserting ? amount : -amount));
        }

        boolean matches(ItemStack stack, int amount) {
            return ItemStack.matches(handler.getStackInSlot(index), expected(stack, amount));
        }

        @Override
        public void close() {
            if (committed) {
                return;
            }
            ItemStack current = handler.getStackInSlot(index);
            if (ItemStack.matches(current, before)) {
                return;
            }
            if (handler instanceof IItemHandlerModifiable writable) {
                writable.setStackInSlot(index, before.copy());
                if (handler instanceof InvWrapper inventory) {
                    inventory.getInv().setChanged();
                }
            } else if (before.isEmpty() || current.isEmpty() || ItemStack.isSameItemSameComponents(current, before)) {
                int missing = before.getCount() - current.getCount();
                if (missing > 0) {
                    handler.insertItem(index, before.copyWithCount(missing), false);
                } else if (missing < 0) {
                    handler.extractItem(index, -missing, false);
                }
            }
            if (!ItemStack.matches(handler.getStackInSlot(index), before)) {
                throw new IllegalStateException("item handler refused to restore slot " + index);
            }
        }
    }
}
