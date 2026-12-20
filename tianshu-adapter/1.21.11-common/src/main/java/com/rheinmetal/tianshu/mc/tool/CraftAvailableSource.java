package com.rheinmetal.tianshu.mc.tool;

import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.game.CraftableRecipe;
import com.rheinmetal.tianshu.api.game.CraftableRecipeList;
import com.rheinmetal.tianshu.api.game.RecipeAvailabilityPort;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeType;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * The 1.21.1 reverse recipe read: every crafting recipe the actor's inventory can pay for.
 *
 * <p>Satisfiability is decided by {@link CraftSource#assignIngredients}, the same routine {@code craft.recipe} uses to
 * consume them. That is the point: a "you can make this" that disagrees with what the crafting tool actually accepts
 * would be worse than no answer, and the only way to keep them in step is to share the routine.</p>
 */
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
        List<CraftableRecipe> craftable = new ArrayList<>();
        for (RecipeHolder<?> held : server.getRecipeManager().getRecipes()) {
            if (!(held.value() instanceof CraftingRecipe recipe) || recipe.getType() != RecipeType.CRAFTING) {
                continue;
            }
            CraftSource.Grid grid = CraftSource.Grid.of(recipe);
            if (!grid.supported()) {
                continue;
            }
            int[] assignment = CraftSource.assignIngredients(holder.inventory(), grid.ingredients());
            if (assignment == null) {
                continue;
            }
            var input = grid.input(holder.inventory(), assignment);
            if (!recipe.matches(input, holder.level())) {
                continue;
            }
            ItemStack output = recipe.assemble(input, holder.level().registryAccess());
            if (output.isEmpty()) {
                continue;
            }
            Identifier outputId = BuiltInRegistries.ITEM.getKey(output.getItem());
            craftable.add(new CraftableRecipe(
                    held.id().toString(),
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
