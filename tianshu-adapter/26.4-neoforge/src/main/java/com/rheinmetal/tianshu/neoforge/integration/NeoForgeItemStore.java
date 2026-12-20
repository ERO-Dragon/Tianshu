package com.rheinmetal.tianshu.neoforge.integration;

import com.rheinmetal.tianshu.api.game.ContainerTransferRequest;
import com.rheinmetal.tianshu.mc.tool.ItemStore;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.transfer.RangedResourceHandler;
import net.neoforged.neoforge.transfer.ResourceHandler;
import net.neoforged.neoforge.transfer.ResourceHandlerUtil;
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
 *
 * <p>A transfer mutation owns one root transaction. Extraction and insertion can therefore be validated together,
 * and a refused or failed transfer closes the root without committing either operation.</p>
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
    public int transfer(Container inventory, ContainerTransferRequest request, ItemStack offered) {
        var block = RangedResourceHandler.ofSingleIndex(handler, request.containerSlot());
        var actor = RangedResourceHandler.ofSingleIndex(VanillaContainerWrapper.of(inventory), request.playerSlot());
        var source = request.toPlayer() ? block : actor;
        var target = request.toPlayer() ? actor : block;

        // A null parent lets NeoForge own one root transaction across both slots. Its move routine probes the source
        // first, inserts what the target accepts, then debits exactly that amount and aborts when the source cannot
        // give it: the handler's own contract decides settlement, including a machine that only ships part of a
        // request, which must not be booked as a smaller move.
        return ResourceHandlerUtil.move(source, target, ItemResource.of(offered)::equals, offered.getCount(), null);
    }

    @Override
    public Mutation beginMutation() {
        Transaction transaction = Transaction.openRoot();
        return new Mutation() {
            private boolean committed;
            private boolean closed;

            @Override
            public ItemStack stackIn(int slot) {
                return NeoForgeItemStore.this.stackIn(slot);
            }

            @Override
            public int slotLimit(int slot, ItemStack stack) {
                return NeoForgeItemStore.this.slotLimit(slot, stack);
            }

            @Override
            public int insert(int slot, ItemStack stack) {
                if (slot < 0 || slot >= size() || stack.isEmpty()) {
                    return 0;
                }
                ItemResource resource = ItemResource.of(stack);
                return handler.insert(slot, resource, stack.getCount(), transaction);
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
                return handler.extract(slot, resource, amount, transaction);
            }

            @Override
            public void prepareCommit() {
            }

            @Override
            public void commit() {
                if (!committed) {
                    transaction.commit();
                    committed = true;
                }
            }

            @Override
            public void complete() {
            }

            @Override
            public void close() {
                if (!closed) {
                    closed = true;
                    transaction.close();
                }
            }
        };
    }
}
