package com.rheinmetal.tianshu.neoforge.integration;

import com.rheinmetal.tianshu.mc.tool.ItemStore;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.transfer.ResourceHandler;
import net.neoforged.neoforge.transfer.item.ItemResource;
import net.neoforged.neoforge.transfer.transaction.Transaction;

/**
 * A NeoForge {@link ResourceHandler} seen as an {@link ItemStore}.
 *
 * <p>21.10 replaced the item handler with the transfer API: a handler is index-addressed and describes its contents
 * as a {@link ItemResource} plus an amount, instead of handing out {@code ItemStack}s. The mapping is still faithful,
 * because index {@code n} here is slot {@code n} of the machine, and the insert and extract calls are delegated rather
 * than reimplemented, so a machine that refuses an item for its own reasons keeps refusing it.</p>
 *
 * <p>Insert and extract are transactional on that API, so each call opens and commits its own root transaction. A
 * caller that wants several slots to move as one unit has to build that transaction itself; the tools move one slot at
 * a time, so a separate transaction per slot is exactly their granularity.</p>
 */
public final class NeoForgeItemStore implements ItemStore {

    private final ResourceHandler<ItemResource> handler;

    public NeoForgeItemStore(ResourceHandler<ItemResource> handler) {
        this.handler = handler;
    }

    @Override
    public int size() {
        return handler.size();
    }

    @Override
    public ItemStack stackIn(int slot) {
        if (slot < 0 || slot >= size()) {
            return ItemStack.EMPTY;
        }
        ItemResource resource = handler.getResource(slot);
        int amount = handler.getAmountAsInt(slot);
        return resource == null || resource.isEmpty() || amount <= 0 ? ItemStack.EMPTY : resource.toStack(amount);
    }

    @Override
    public boolean canPlace(int slot, ItemStack stack) {
        return slot >= 0 && slot < size() && !stack.isEmpty() && handler.isValid(slot, ItemResource.of(stack));
    }

    @Override
    public int slotLimit(int slot, ItemStack stack) {
        if (!canPlace(slot, stack)) {
            return 0;
        }
        ItemResource wanted = ItemResource.of(stack);
        // The capacity is reported per resource, so an existing amount only subtracts when it is the same resource.
        int stored = wanted.equals(handler.getResource(slot)) ? handler.getAmountAsInt(slot) : 0;
        int capacity = handler.getCapacityAsInt(slot, wanted);
        return Math.max(0, Math.min(capacity, stack.getMaxStackSize()) - stored);
    }

    @Override
    public int insert(int slot, ItemStack stack) {
        if (slot < 0 || slot >= size() || stack.isEmpty()) {
            return 0;
        }
        ItemResource resource = ItemResource.of(stack);
        try (Transaction transaction = Transaction.openRoot()) {
            // The handler decides what it takes; the returned count says how much went in.
            int inserted = handler.insert(slot, resource, stack.getCount(), transaction);
            transaction.commit();
            return inserted;
        }
    }

    @Override
    public int extract(int slot, int amount) {
        if (slot < 0 || slot >= size() || amount <= 0) {
            return 0;
        }
        ItemResource resource = handler.getResource(slot);
        if (resource == null || resource.isEmpty()) {
            return 0;
        }
        try (Transaction transaction = Transaction.openRoot()) {
            int extracted = handler.extract(slot, resource, amount, transaction);
            transaction.commit();
            return extracted;
        }
    }

    @Override
    public void changed() {
        // The handler notifies its own block entity on insert and extract; there is nothing to tell it here.
    }
}
