package com.rheinmetal.tianshu.mc.tool;

import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.display.RecipeDisplay;
import net.minecraft.world.item.crafting.display.SlotDisplay;

import java.util.ArrayList;
import java.util.List;

/**
 * What a recipe produces, for the tools that only need to name the output.
 *
 * <p>1.21.2 took the stand-alone answer away: a recipe no longer reports a result item on its own, it either assembles
 * one from inputs or describes itself as a {@link RecipeDisplay}. Both readers here want the same thing — "this recipe
 * makes that item" — so the two ways of asking live in one place instead of one tool each inventing its own.</p>
 */
final class RecipeOutputs {

    private RecipeOutputs() {
    }

    /**
     * The item a crafting recipe makes, assembled from one item per required ingredient.
     *
     * <p>Where the ingredients sit does not change what a crafting recipe produces, so one representative item each is
     * enough; the caller already holds the placement information it used to check that the ingredients are affordable.</p>
     */
    static ItemStack assembled(CraftingRecipe recipe, List<Ingredient> required, HolderLookup.Provider registries) {
        List<ItemStack> stacks = new ArrayList<>(9);
        for (Ingredient ingredient : required) {
            List<Holder<Item>> items = ingredient.items();
            stacks.add(items.isEmpty() ? ItemStack.EMPTY : new ItemStack(items.getFirst().value()));
        }
        while (stacks.size() < 9) {
            stacks.add(ItemStack.EMPTY);
        }
        return recipe.assemble(CraftingInput.of(3, 3, stacks.subList(0, 9)), registries);
    }

    /**
     * The items a recipe displays as its result, for recipes of any type.
     *
     * <p>A display may name its result directly, or describe it as a composition; the composition is walked because that
     * is how the game itself builds one out of the pieces.</p>
     */
    static List<ItemStack> displayed(Recipe<?> recipe) {
        List<ItemStack> results = new ArrayList<>();
        for (RecipeDisplay display : recipe.display()) {
            collect(display.result(), results);
        }
        return results;
    }

    private static void collect(SlotDisplay slot, List<ItemStack> results) {
        if (slot instanceof SlotDisplay.ItemStackSlotDisplay stack) {
            if (!stack.stack().isEmpty()) {
                results.add(stack.stack());
            }
        } else if (slot instanceof SlotDisplay.ItemSlotDisplay item) {
            results.add(new ItemStack(item.item().value()));
        } else if (slot instanceof SlotDisplay.Composite composite) {
            for (SlotDisplay part : composite.contents()) {
                collect(part, results);
            }
        }
    }
}