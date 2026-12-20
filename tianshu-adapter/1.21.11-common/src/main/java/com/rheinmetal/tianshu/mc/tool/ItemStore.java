package com.rheinmetal.tianshu.mc.tool;

import com.rheinmetal.tianshu.api.game.ContainerTransferRequest;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;

/**
 * An item storage as the game-side tools see it: slots, what is in them, and how much they take.
 *
 * <p>This exists because "a place that holds items" is not one class in Minecraft. Vanilla containers implement
 * {@code Container}; modded machines usually expose a loader item handler instead, and a machine that exposes only a
 * handler is invisible to anything that insists on {@code Container}. Reading one and writing the other is how the tools
 * ended up unable to see the inventory of most modern modded machines.</p>
 *
 * <p>The contract is deliberately slot-addressed, because that is what the tool API promises: {@code container.inspect}
 * reports a slot index, and {@code container.transfer} moves by that index, so whatever store sits behind them has to
 * agree on what a slot is. A store that cannot address its slots cannot implement this honestly, and must not pretend
 * to.</p>
 */
public interface ItemStore {

    /** A store with no slots: "this block holds nothing I can address". */
    ItemStore NONE = new ItemStore() {
        @Override
        public int size() {
            return 0;
        }

        @Override
        public ItemStack stackIn(int slot) {
            return ItemStack.EMPTY;
        }

        @Override
        public int slotLimit(int slot, ItemStack stack) {
            return 0;
        }

        @Override
        public int transfer(Container inventory, ContainerTransferRequest request, ItemStack offered) {
            return 0;
        }
    };

    int size();

    /** The stack in a slot; {@link ItemStack#EMPTY} for an empty slot or an index outside the store. */
    ItemStack stackIn(int slot);

    /** How many items fit in this slot for a compatible stack, before attempting the write. */
    int slotLimit(int slot, ItemStack stack);

    /**
     * Moves up to the offered count between the two validated slots. The block store owns the whole
     * operation so it can enlist the actor inventory in the same transaction. Returns the count
     * committed on both sides, or zero when the transfer was refused.
     */
    int transfer(Container inventory, ContainerTransferRequest request, ItemStack offered);
}
