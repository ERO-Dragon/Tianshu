package com.rheinmetal.tianshu.mc.tool;

import com.rheinmetal.tianshu.api.game.ContainerTransferRequest;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;

import java.util.LinkedHashMap;
import java.util.Map;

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
    public boolean canPlace(int slot, ItemStack stack) {
        return slot >= 0 && slot < size() && !stack.isEmpty() && container.canPlaceItem(slot, stack);
    }

    @Override
    public int slotLimit(int slot, ItemStack stack) {
        if (!canPlace(slot, stack)) {
            return 0;
        }
        ItemStack existing = container.getItem(slot);
        int limit = Math.min(stack.getMaxStackSize(), container.getMaxStackSize(stack));
        if (existing.isEmpty()) {
            return limit;
        }
        if (!ItemStack.isSameItemSameComponents(existing, stack)) {
            return 0;
        }
        return Math.max(0, limit - existing.getCount());
    }

    @Override
    public int transfer(Container inventory, ContainerTransferRequest request, ItemStack offered) {
        if (inventory == null || request == null || offered == null || offered.isEmpty()
                || request.containerSlot() < 0 || request.containerSlot() >= size()
                || request.playerSlot() < 0 || request.playerSlot() >= inventory.getContainerSize()
                || container == inventory && request.containerSlot() == request.playerSlot()) {
            return 0;
        }

        try (Slot block = new Slot(container, request.containerSlot());
             Slot actor = new Slot(inventory, request.playerSlot())) {
            Slot source = request.toPlayer() ? block : actor;
            Slot target = request.toPlayer() ? actor : block;
            if (source.before.isEmpty() || !ItemStack.isSameItemSameComponents(source.before, offered)) {
                return 0;
            }
            int amount = Math.min(offered.getCount(), target.spaceFor(offered));
            if (amount <= 0 || !source.container.canTakeItem(target.container, source.index, source.before.copy())) {
                return 0;
            }

            ItemStack removed = source.container.removeItem(source.index, amount);
            int moved = removed == null ? 0 : removed.getCount();
            if (moved <= 0 || moved > amount || !ItemStack.isSameItemSameComponents(removed, offered)) {
                return 0;
            }
            ItemStack updated = offered.copyWithCount(target.before.getCount() + moved);
            target.container.setItem(target.index, updated.copy());
            source.container.setChanged();
            target.container.setChanged();

            if (!source.matches(source.before.copyWithCount(source.before.getCount() - moved))
                    || !target.matches(updated)) {
                return 0;
            }
            source.committed = true;
            target.committed = true;
            return moved;
        }
    }

    private int insert(int slot, ItemStack stack) {
        int moved = Math.min(stack.getCount(), slotLimit(slot, stack));
        if (moved <= 0) {
            return 0;
        }
        int before = container.getItem(slot).getCount();
        ItemStack existing = container.getItem(slot);
        if (existing.isEmpty()) {
            ItemStack placed = stack.copy();
            placed.setCount(moved);
            container.setItem(slot, placed);
        } else {
            ItemStack updated = existing.copy();
            updated.grow(moved);
            container.setItem(slot, updated);
        }
        // Report what the container actually stored. A container is free to clamp what it accepts, and the caller
        // settles on this number: a predicted one would book a move that never happened.
        return Math.max(0, container.getItem(slot).getCount() - before);
    }

    private int extract(int slot, int amount) {
        ItemStack existing = stackIn(slot);
        if (existing.isEmpty() || amount <= 0) {
            return 0;
        }
        int before = existing.getCount();
        int moved = Math.min(amount, before);
        ItemStack remaining = existing.copy();
        remaining.shrink(moved);
        if (remaining.isEmpty()) {
            container.setItem(slot, ItemStack.EMPTY);
        } else {
            container.setItem(slot, remaining);
        }
        // Same as insert: a container that clamps what it takes cannot be settled against the requested amount.
        return Math.max(0, before - container.getItem(slot).getCount());
    }

    /** Vanilla containers can veto extraction or apply storage-specific removal behavior. */
    private static final class Slot implements AutoCloseable {
        private final Container container;
        private final int index;
        private final ItemStack before;
        private boolean committed;

        private Slot(Container container, int index) {
            this.container = container;
            this.index = index;
            this.before = container.getItem(index).copy();
        }

        private int spaceFor(ItemStack stack) {
            if (!container.canPlaceItem(index, stack)) {
                return 0;
            }
            if (!before.isEmpty() && !ItemStack.isSameItemSameComponents(before, stack)) {
                return 0;
            }
            int capacity = Math.min(stack.getMaxStackSize(), container.getMaxStackSize(stack));
            return Math.max(0, capacity - before.getCount());
        }

        private boolean matches(ItemStack expected) {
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

    @Override
    public Mutation beginMutation() {
        return new ContainerMutation();
    }

    private final class ContainerMutation implements Mutation {
        private final Map<Integer, ItemStack> before = new LinkedHashMap<>();
        private boolean complete;
        private boolean closed;

        @Override
        public ItemStack stackIn(int slot) {
            return ContainerStore.this.stackIn(slot);
        }

        @Override
        public int slotLimit(int slot, ItemStack stack) {
            return ContainerStore.this.slotLimit(slot, stack);
        }

        @Override
        public int insert(int slot, ItemStack stack) {
            remember(slot);
            return ContainerStore.this.insert(slot, stack);
        }

        @Override
        public int extract(int slot, int amount) {
            remember(slot);
            return ContainerStore.this.extract(slot, amount);
        }

        @Override
        public void prepareCommit() {
            if (!before.isEmpty()) {
                container.setChanged();
            }
        }

        @Override
        public void commit() {
        }

        @Override
        public void complete() {
            complete = true;
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            if (complete || before.isEmpty()) {
                return;
            }

            Throwable rollbackFailure = null;
            for (var entry : before.entrySet()) {
                try {
                    container.setItem(entry.getKey(), entry.getValue().copy());
                } catch (RuntimeException | Error failure) {
                    rollbackFailure = combine(rollbackFailure, failure);
                }
            }
            try {
                container.setChanged();
            } catch (RuntimeException | Error failure) {
                rollbackFailure = combine(rollbackFailure, failure);
            }
            rethrow(rollbackFailure);
        }

        private void remember(int slot) {
            if (slot >= 0 && slot < size()) {
                before.computeIfAbsent(slot, index -> stackIn(index).copy());
            }
        }
    }

    private static Throwable combine(Throwable previous, Throwable next) {
        if (previous == null) {
            return next;
        }
        if (previous != next) {
            previous.addSuppressed(next);
        }
        return previous;
    }

    private static void rethrow(Throwable failure) {
        if (failure instanceof RuntimeException runtimeFailure) {
            throw runtimeFailure;
        }
        if (failure instanceof Error error) {
            throw error;
        }
    }
}
