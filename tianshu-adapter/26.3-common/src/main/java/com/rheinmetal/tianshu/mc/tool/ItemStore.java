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
        public boolean canPlace(int slot, ItemStack stack) {
            return false;
        }

        @Override
        public int slotLimit(int slot, ItemStack stack) {
            return 0;
        }

        @Override
        public Mutation beginMutation() {
            return new Mutation() {
                @Override
                public ItemStack stackIn(int slot) {
                    return ItemStack.EMPTY;
                }

                @Override
                public int slotLimit(int slot, ItemStack stack) {
                    return 0;
                }

                @Override
                public int insert(int slot, ItemStack stack) {
                    return 0;
                }

                @Override
                public int extract(int slot, int amount) {
                    return 0;
                }

                @Override
                public void prepareCommit() {
                }

                @Override
                public void commit() {
                }

                @Override
                public void complete() {
                }

                @Override
                public void close() {
                }
            };
        }
    };

    int size();

    /** The stack in a slot; {@link ItemStack#EMPTY} for an empty slot or an index outside the store. */
    ItemStack stackIn(int slot);

    /** Whether this store would accept the item here at all. */
    boolean canPlace(int slot, ItemStack stack);

    /** The most of this stack that fits in the slot as it is now. */
    int slotLimit(int slot, ItemStack stack);

    /** Opens a rollback-capable mutation for a multi-store transfer. */
    Mutation beginMutation();

    /**
     * Moves up to the offered count between the two validated slots. The store owns the whole operation so it can
     * enlist the actor inventory in the same transaction and settle on the count that really moved. Returns the count
     * committed on both sides, or zero when the transfer was refused.
     *
     * <p>Settlement belongs here because only the store knows what its slot really did: a vanilla container can clamp
     * a write, and a loader handler can hand over fewer than the requested amount. The default implementation drives
     * the mutation API in {@link ItemStoreTransfer}; a store with a native transaction overrides this so its own
     * routine owns the commit.</p>
     */
    default int transfer(Container inventory, ContainerTransferRequest request, ItemStack offered) {
        ContainerStore actor = new ContainerStore(inventory);
        return request.toPlayer()
                ? ItemStoreTransfer.move(this, request.containerSlot(), actor, request.playerSlot(), offered)
                : ItemStoreTransfer.move(actor, request.playerSlot(), this, request.containerSlot(), offered);
    }

    /**
     * One participant in a transfer spanning two stores.
     *
     * <p>The coordinator first prepares every participant, then commits each native transaction, and only then
     * completes them. Current transfers pair the player's vanilla inventory with one resolved block store, so at most
     * one participant has an independently committed native transaction. Supporting multiple native participants
     * requires a shared transaction strategy before expanding this contract. Closing before commit restores local
     * mutations or aborts the native transaction.</p>
     */
    interface Mutation extends AutoCloseable {
        ItemStack stackIn(int slot);

        int slotLimit(int slot, ItemStack stack);

        /** Puts as much of {@code stack} into the slot as fits and reports the actual amount. */
        int insert(int slot, ItemStack stack);

        /** Removes up to {@code amount} from the slot and reports the actual amount. */
        int extract(int slot, int amount);

        /** Performs fallible preparation and notifications before any native transaction is committed. */
        void prepareCommit();

        /** Commits a store-native transaction, if it has one. */
        void commit();

        /** Seals this mutation after every participant has committed. Must not perform fallible work. */
        void complete();

        @Override
        void close();
    }
}
