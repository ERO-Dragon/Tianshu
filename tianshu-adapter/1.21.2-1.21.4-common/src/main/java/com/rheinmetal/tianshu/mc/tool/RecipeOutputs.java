package com.rheinmetal.tianshu.mc.tool;

import net.minecraft.util.context.ContextMap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.display.RecipeDisplay;

import java.util.ArrayList;
import java.util.List;

/** Resolves the outputs shown by the recipe book without needing an actor's inventory. */
final class RecipeOutputs {

    private RecipeOutputs() {
    }

    /**
     * The items a recipe displays as its result, for recipes of any type.
     *
     * <p>The game's resolver handles concrete items, item tags, alternatives, remainders and other display variants,
     * including variants registered by other mods.</p>
     */
    static List<ItemStack> displayed(List<RecipeDisplay> displays, ContextMap context) {
        List<ItemStack> results = new ArrayList<>();
        for (RecipeDisplay display : displays) {
            for (ItemStack result : display.result().resolveForStacks(context)) {
                if (!result.isEmpty()) {
                    results.add(result);
                }
            }
        }
        return List.copyOf(results);
    }
}
