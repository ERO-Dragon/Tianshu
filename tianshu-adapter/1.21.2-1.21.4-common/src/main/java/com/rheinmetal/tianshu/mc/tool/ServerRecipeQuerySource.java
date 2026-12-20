package com.rheinmetal.tianshu.mc.tool;

import com.rheinmetal.tianshu.api.game.RecipeInfo;
import com.rheinmetal.tianshu.api.game.RecipeQuery;
import com.rheinmetal.tianshu.api.game.RecipeQueryPort;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.context.ContextMap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.display.SlotDisplayContext;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** Server-side recipe lookup for the lines that carry recipe holders. */
public final class ServerRecipeQuerySource implements RecipeQueryPort {

    private final MinecraftServer server;

    public ServerRecipeQuerySource(MinecraftServer server) {
        this.server = server;
    }

    @Override
    public CompletableFuture<List<RecipeInfo>> query(RecipeQuery query) {
        return CompletableFuture.supplyAsync(() -> lookup(query), server);
    }

    private List<RecipeInfo> lookup(RecipeQuery query) {
        ResourceLocation output = ResourceLocation.tryParse(query.outputItemId());
        if (output == null) {
            return List.of();
        }
        List<RecipeInfo> found = new ArrayList<>();
        ContextMap displayContext = SlotDisplayContext.fromLevel(server.overworld());
        for (RecipeHolder<?> holder : server.getRecipeManager().getRecipes()) {
            Recipe<?> recipe = holder.value();
            ResourceLocation produced = producedBy(recipe, output, displayContext);
            if (produced == null) {
                continue;
            }
            found.add(new RecipeInfo(holder.id().location().toString(), typeId(recipe), inputs(recipe), produced.toString()));
            if (found.size() >= query.limit()) {
                break;
            }
        }
        return List.copyOf(found);
    }

    private static String typeId(Recipe<?> recipe) {
        ResourceLocation id = BuiltInRegistries.RECIPE_TYPE.getKey(recipe.getType());
        return id == null ? "unknown" : id.toString();
    }

    private static List<String> inputs(Recipe<?> recipe) {
        List<String> inputs = new ArrayList<>();
        for (Ingredient ingredient : recipe.placementInfo().ingredients()) {
            List<net.minecraft.core.Holder<net.minecraft.world.item.Item>> choices = ingredient.items().toList();
            if (choices.isEmpty()) {
                continue;
            }
            ResourceLocation id = BuiltInRegistries.ITEM.getKey(choices.getFirst().value());
            if (id != null) {
                inputs.add(id.toString());
            }
        }
        return List.copyOf(inputs);
    }

    /**
     * The id this recipe displays as its result, when it is the one being asked for.
     *
     * <p>1.21.2 removed {@code getResultItem}: the recipe's display resolves its output using the active level context,
     * including displays that expand tags or alternatives into multiple item stacks.</p>
     */
    private static ResourceLocation producedBy(Recipe<?> recipe, ResourceLocation wanted, ContextMap displayContext) {
        for (ItemStack result : RecipeOutputs.displayed(recipe.display(), displayContext)) {
            ResourceLocation id = BuiltInRegistries.ITEM.getKey(result.getItem());
            if (wanted.equals(id)) {
                return id;
            }
        }
        return null;
    }
}
