package com.rheinmetal.tianshu.neoforge.integration;

import com.rheinmetal.tianshu.api.game.ContainerTransferRequest;
import com.rheinmetal.tianshu.mc.tool.ItemStore;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.transfer.ResourceHandler;
import net.neoforged.neoforge.transfer.item.ItemResource;
import net.neoforged.neoforge.transfer.item.VanillaContainerWrapper;
import net.neoforged.neoforge.transfer.transaction.Transaction;

/**
 * A NeoForge {@link ResourceHandler} seen as an {@link ItemStore}.
 *
 * <p>21.10 replaced the item handler with the transfer API: a handler is index-addressed and describes its contents
 * as a {@link ItemResource} plus an amount, instead of handing out {@code ItemStack}s. The mapping is still faithful,
 * because index {@code n} here is slot {@code n} of the machine, and the insert and extract calls are delegated rather
 * than reimplemented, so a machine that refuses an item for its own reasons keeps refusing it.</p>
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
    public int slotLimit(int slot, ItemStack stack) {
        if (slot < 0 || slot >= size() || stack.isEmpty()) {
            return 0;
        }
        ItemResource resource = ItemResource.of(stack);
        if (!handler.isValid(slot, resource)) {
            return 0;
        }
        long storedAmount = handler.getAmountAsLong(slot);
        ItemResource stored = handler.getResource(slot);
        if (storedAmount > 0 && (stored == null || !stored.equals(resource))) {
            return 0;
        }
        long capacity = handler.getCapacityAsLong(slot, resource);
        long remaining = Math.max(0L, capacity - storedAmount);
        return (int) Math.min(remaining, Integer.MAX_VALUE);
    }

    @Override
    public int transfer(Container inventory, ContainerTransferRequest request, ItemStack offered) {
        var actor = VanillaContainerWrapper.of(inventory);
        var source = request.toPlayer() ? handler : actor;
        var target = request.toPlayer() ? actor : handler;
        int sourceSlot = request.toPlayer() ? request.containerSlot() : request.playerSlot();
        int targetSlot = request.toPlayer() ? request.playerSlot() : request.containerSlot();
        int actorCount = inventory.getItem(request.playerSlot()).getCount();
        ItemResource resource = ItemResource.of(offered);

        // Both slots participate in the same transaction. A machine can dispense fewer items than requested,
        // but the recipient must accept the entire debit. A short write aborts both journals.
        try (Transaction transaction = Transaction.openRoot()) {
            int taken = source.extract(sourceSlot, resource, offered.getCount(), transaction);
            if (taken <= 0 || taken > offered.getCount()
                    || target.insert(targetSlot, resource, taken, transaction) != taken) {
                return 0;
            }
            int expected = request.toPlayer() ? actorCount + taken : actorCount - taken;
            if (!ItemStack.matches(inventory.getItem(request.playerSlot()), offered.copyWithCount(expected))) {
                return 0;
            }
            transaction.commit();
            return taken;
        }
    }
}
