package com.rheinmetal.tianshu.mc.tool;

import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.game.CraftableRecipe;
import com.rheinmetal.tianshu.api.game.CraftableRecipeList;
import com.rheinmetal.tianshu.api.game.RecipeAvailabilityPort;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeType;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** Lists affordable recipes, including those the actor needs to take to a crafting table. */
public final class CraftAvailableSource implements RecipeAvailabilityPort {

    private static final int DEFAULT_LIMIT = 20;
    private static final int MAX_LIMIT = 64;

    private final MinecraftServer server;

    public CraftAvailableSource(MinecraftServer server) {
        this.server = server;
    }

    @Override
    public CompletableFuture<CraftableRecipeList> available(ActorRef actor, int limit) {
        return CompletableFuture.supplyAsync(() -> availableNow(actor, limit), server);
    }

    private CraftableRecipeList availableNow(ActorRef actor, int limit) {
        int bounded = limit <= 0 ? DEFAULT_LIMIT : Math.min(limit, MAX_LIMIT);
        ToolActor holder = ToolActors.resolve(server, actor).orElse(null);
        if (holder == null || holder.inventory() == null) {
            return new CraftableRecipeList(List.of(), bounded);
        }
        Container inventory = holder.inventory();
        List<CraftableRecipe> craftable = new ArrayList<>();
        for (RecipeHolder<?> held : server.getRecipeManager().getRecipes()) {
            if (!(held.value() instanceof CraftingRecipe recipe) || recipe.getType() != RecipeType.CRAFTING) {
                continue;
            }
            CraftSource.Grid grid = CraftSource.Grid.of(recipe);
            if (!grid.supported()) {
                continue;
            }
            int[] assignment = CraftSource.assignIngredients(inventory, grid.placement().ingredients());
            if (assignment == null) {
                continue;
            }
            CraftingInput input = grid.input(inventory, assignment);
            if (!recipe.matches(input, holder.level())) {
                continue;
            }
            ItemStack output = recipe.assemble(input, holder.level().registryAccess());
            if (output.isEmpty()) {
                continue;
            }
            ResourceLocation outputId = BuiltInRegistries.ITEM.getKey(output.getItem());
            craftable.add(new CraftableRecipe(
                    held.id().location().toString(),
                    outputId == null ? "" : outputId.toString(),
                    output.getCount(),
                    grid.needsTable()));
            if (craftable.size() >= bounded) {
                break;
            }
        }
        return new CraftableRecipeList(craftable, bounded);
    }
}
