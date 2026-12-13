package com.rheinmetal.tianshu.mc.tool;

import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.display.RecipeDisplay;
import net.minecraft.world.item.crafting.display.SlotDisplay;
import net.minecraft.world.item.crafting.display.SlotDisplayContext;
import net.minecraft.world.item.crafting.display.StonecutterRecipeDisplay;

import java.util.List;

public final class RecipeOutputsGameTests {
    public void resolvesTagBasedRecipeResults(GameTestHelper helper) {
        RecipeDisplay display = new StonecutterRecipeDisplay(
                new SlotDisplay.ItemSlotDisplay(Items.STONE),
                new SlotDisplay.TagSlotDisplay(ItemTags.PLANKS),
                new SlotDisplay.ItemSlotDisplay(Items.STONECUTTER));

        helper.succeedWhen(() -> {
            List<ItemStack> results = RecipeOutputs.displayed(
                    List.of(display), SlotDisplayContext.fromLevel(helper.getLevel()));
            if (results.stream().noneMatch(stack -> stack.is(Items.OAK_PLANKS))) {
                throw new AssertionError("tag-based result display did not resolve to oak planks: " + results);
            }
        });
    }
}
