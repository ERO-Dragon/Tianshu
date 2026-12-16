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
    public int transfer(Container inventory, ContainerTransferRequest request, ItemStack offered) {
        var block = RangedResourceHandler.ofSingleIndex(handler, request.containerSlot());
        var actor = RangedResourceHandler.ofSingleIndex(VanillaContainerWrapper.of(inventory), request.playerSlot());
        var source = request.toPlayer() ? block : actor;
        var target = request.toPlayer() ? actor : block;

        // A null parent lets NeoForge own one root transaction across both slots. Its move routine
        // simulates extraction and aborts if the final debit differs from the accepted amount.
        return ResourceHandlerUtil.move(source, target, ItemResource.of(offered)::equals, offered.getCount(), null);
    }
}
