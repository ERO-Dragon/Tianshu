package com.rheinmetal.tianshu.mc.tool;

import net.minecraft.world.entity.player.StackedContents;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.inventory.CraftingContainer;

import java.util.ArrayList;
import java.util.List;

/**
 * The recipe grid a craft is checked against.
 *
 * <p>1.20.6 asks a crafting recipe for a {@link CraftingContainer}: the recipe reads the items, may fill the
 * ingredient counter and may take its own remaining items. Nothing is ever drained below the working copy, so the
 * grid answers those questions from a list and ignores the menu callbacks a real crafting screen would receive.</p>
 */
final class CraftingGrid implements CraftingContainer {
    private final int width;
    private final int height;
    private final List<ItemStack> items;

    CraftingGrid(int width, int height, List<ItemStack> items) {
        this.width = width;
        this.height = height;
        this.items = new ArrayList<>(items);
    }

    @Override
    public int getWidth() {
        return width;
    }

    @Override
    public int getHeight() {
        return height;
    }

    @Override
    public List<ItemStack> getItems() {
        return items;
    }

    @Override
    public int getContainerSize() {
        return items.size();
    }

    @Override
    public boolean isEmpty() {
        return items.stream().allMatch(ItemStack::isEmpty);
    }

    @Override
    public ItemStack getItem(int slot) {
        return slot >= 0 && slot < items.size() ? items.get(slot) : ItemStack.EMPTY;
    }

    @Override
    public ItemStack removeItem(int slot, int count) {
        ItemStack stack = getItem(slot);
        if (stack.isEmpty() || count <= 0) {
            return ItemStack.EMPTY;
        }
        ItemStack taken = stack.split(count);
        items.set(slot, stack);
        return taken;
    }

    @Override
    public ItemStack removeItemNoUpdate(int slot) {
        ItemStack stack = getItem(slot);
        items.set(slot, ItemStack.EMPTY);
        return stack;
    }

    @Override
    public void setItem(int slot, ItemStack stack) {
        if (slot >= 0 && slot < items.size()) {
            items.set(slot, stack);
        }
    }

    @Override
    public void setChanged() {
    }

    @Override
    public boolean stillValid(net.minecraft.world.entity.player.Player player) {
        return true;
    }

    @Override
    public void clearContent() {
        items.replaceAll(stack -> ItemStack.EMPTY);
    }

    @Override
    public void fillStackedContents(StackedContents contents) {
        for (ItemStack stack : items) {
            contents.accountSimpleStack(stack);
        }
    }
}
