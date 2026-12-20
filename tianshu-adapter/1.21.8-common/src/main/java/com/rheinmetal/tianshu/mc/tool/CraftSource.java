package com.rheinmetal.tianshu.mc.tool;

import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.entity.ActionOutcome;
import com.rheinmetal.tianshu.api.game.CraftPort;
import com.rheinmetal.tianshu.api.game.CraftRequest;
import com.rheinmetal.tianshu.api.game.CraftResult;
import com.rheinmetal.tianshu.api.game.DroppedItem;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingInput;
import it.unimi.dsi.fastutil.ints.IntList;
import net.minecraft.world.item.crafting.PlacementInfo;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.level.block.Blocks;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * The 1.21.1 crafting: consumes one item per ingredient and hands the result to the actor.
 *
 * <p>Rules kept deliberately explicit: only crafting-table recipes are accepted, the actor must stand near a
 * crafting table, and the whole call is all-or-nothing — if one ingredient is missing, nothing is consumed. A
 * player and an agent body follow the same rules; only the inventory behind them differs.</p>
 */
public final class CraftSource implements CraftPort {

    private static final int CRAFTING_TABLE_RADIUS = 4;
    private static final int MAIN_INVENTORY_SIZE = InventorySnapshots.MAIN_SLOTS;

    private final MinecraftServer server;

    public CraftSource(MinecraftServer server) {
        this.server = server;
    }

    @Override
    @Deprecated
    public CompletableFuture<CraftResult> craft(String playerId, CraftRequest request) {
        return craft(ActorRef.player(playerId, false), request);
    }

    @Override
    public CompletableFuture<CraftResult> craft(ActorRef actor, CraftRequest request) {
        return CompletableFuture.supplyAsync(() -> {
            ToolActor holder = ToolActors.resolve(server, actor).orElse(null);
            ActionReports.Capture before = ActionReports.capture(actor, holder);
            List<DroppedItem> drops = new ArrayList<>();
            CraftResult result = craftNow(actor, holder, request, drops);
            return result.withReport(ActionReports.of(ActionReports.subjectOf(actor),
                    result.crafted() ? ActionOutcome.DONE : ActionOutcome.NO_EFFECT, result.message(), before,
                    ActionReports.capture(actor, holder), drops, List.of()).exact());
        }, server);
    }

    private static CraftResult craftNow(ActorRef actor, ToolActor holder, CraftRequest request, List<DroppedItem> drops) {
        if (holder == null) {
            return failure(actor.kind() == ActorRef.Kind.BODY
                    ? "the agent body is not present"
                    : "the player is not online");
        }
        Container inventory = holder.inventory();
        if (inventory == null) {
            return failure("that agent body has no inventory");
        }
        ServerLevel level = holder.level();
        ResourceLocation id = ResourceLocation.tryParse(request.recipeId());
        if (id == null) {
            return failure("that is not a recipe id");
        }
        Optional<RecipeHolder<?>> found = level.getServer().getRecipeManager().byKey(net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.RECIPE, id));
        if (found.isEmpty()) {
            return failure("no such recipe");
        }
        Recipe<?> recipe = found.get().value();
        if (!(recipe instanceof CraftingRecipe crafting)) {
            return failure("only crafting-table recipes are supported");
        }
        Grid grid = Grid.of(crafting);
        if (!grid.supported()) {
            return failure("only crafting-table recipes are supported");
        }
        if (grid.needsTable() && !craftingTableNearby(BlockPos.containing(holder.position()), level)) {
            return failure("a crafting table is required nearby");
        }
        int[] assignment = assignIngredients(inventory, grid.ingredients());
        if (assignment == null) {
            // Say what was wanted: "missing ingredients" alone cannot tell a give that never arrived from a recipe
            // this line reads differently.
            return failure("the actor is missing ingredients for " + id + ": " + wanted(grid.ingredients())
                    + "; holds " + held(inventory));
        }
        // 1.21.5 hands out the placement as "which ingredient goes in which grid cell", and the recipe is matched
        // against that grid. Filling the cells in ingredient order instead would shift every shape that has a gap
        // (a pickaxe, a torch) and the recipe would refuse a grid that was built from its own ingredients.
        CraftingInput input = grid.input(inventory, assignment);
        if (!crafting.matches(input, level)) {
            return failure("the ingredients at hand do not match " + id + ": " + wanted(grid.ingredients()));
        }
        ItemStack crafted = crafting.assemble(input, level.registryAccess());
        if (crafted.isEmpty()) {
            return failure("the recipe produces nothing");
        }
        drops.addAll(settle(holder, assignment, crafted, crafting.getRemainingItems(input)));
        return new CraftResult(BuiltInRegistries.ITEM.getKey(crafted.getItem()).toString(), crafted.getCount(),
                true, "crafted");
    }

    /** The grid a recipe is laid out on, shared by availability and execution. */
    record Grid(int width, int height, List<Ingredient> ingredients, IntList slotsToIngredientIndex) {

        private static final int PLAYER_SIDE = 2;
        private static final int TABLE_SIDE = 3;

        static Grid of(CraftingRecipe recipe) {
            PlacementInfo placement = recipe.placementInfo();
            List<Ingredient> ingredients = placement.ingredients();
            int width = recipe instanceof ShapedRecipe shaped ? shaped.getWidth()
                    : (ingredients.size() > 4 ? TABLE_SIDE : PLAYER_SIDE);
            int height = recipe instanceof ShapedRecipe shaped ? shaped.getHeight() : width;
            return new Grid(width, height, ingredients, placement.slotsToIngredientIndex());
        }

        boolean supported() {
            return !ingredients.isEmpty() && width > 0 && height > 0
                    && width <= TABLE_SIDE && height <= TABLE_SIDE && ingredients.size() <= width * height;
        }

        boolean needsTable() {
            return width > PLAYER_SIDE || height > PLAYER_SIDE;
        }

        CraftingInput input(Container inventory, int[] assignment) {
            List<ItemStack> stacks = new ArrayList<>(width * height);
            for (int cell = 0; cell < width * height; cell++) {
                int ingredient = cell < slotsToIngredientIndex.size()
                        ? slotsToIngredientIndex.getInt(cell) : -1;
                int slot = ingredient < 0 || ingredient >= assignment.length ? -1 : assignment[ingredient];
                stacks.add(slot < 0 ? ItemStack.EMPTY : inventory.getItem(slot).copyWithCount(1));
            }
            return CraftingInput.of(width, height, stacks);
        }
    }

    /** A recipe settles as one change, including the containers returned by its ingredients. */
    static List<DroppedItem> settle(ToolActor holder, int[] assignment, ItemStack crafted, List<ItemStack> leftovers) {
        Container inventory = holder.inventory();
        ItemStack[] before = new ItemStack[MAIN_INVENTORY_SIZE];
        for (int slot = 0; slot < before.length; slot++) {
            before[slot] = inventory.getItem(slot).copy();
        }
        List<ToolActor.Drop> drops = new ArrayList<>();
        try {
            for (int slot : assignment) {
                if (slot >= 0) {
                    inventory.removeItem(slot, 1);
                }
            }
            deliver(holder, crafted, drops);
            for (ItemStack remaining : leftovers) {
                deliver(holder, remaining, drops);
            }
        } catch (RuntimeException | Error failure) {
            rollback(inventory, before, drops, failure);
            throw failure;
        }
        InventorySync.inventoryChanged(holder);
        return drops.stream().map(ToolActor.Drop::item).toList();
    }

    private static void deliver(ToolActor holder, ItemStack stack, List<ToolActor.Drop> drops) {
        if (stack.isEmpty()) {
            return;
        }
        int placed = Inventories.add(holder.inventory(), stack, MAIN_INVENTORY_SIZE);
        if (placed < stack.getCount()) {
            drops.add(holder.drop(stack.copyWithCount(stack.getCount() - placed)));
        }
    }

    private static void rollback(Container inventory, ItemStack[] before, List<ToolActor.Drop> drops, Throwable failure) {
        for (ToolActor.Drop drop : drops) {
            Inventories.undo(failure, drop.discard());
        }
        for (int slot = 0; slot < before.length; slot++) {
            if (!ItemStack.matches(inventory.getItem(slot), before[slot])) {
                int index = slot;
                Inventories.undo(failure, () -> inventory.setItem(index, before[index]));
            }
        }
        Inventories.undo(failure, inventory::setChanged);
    }

    /** What the actor actually holds, so a give that never arrived is visible without another run. */
    private static String held(Container inventory) {
        StringBuilder text = new StringBuilder();
        int slots = Math.min(MAIN_INVENTORY_SIZE, inventory.getContainerSize());
        for (int slot = 0; slot < slots; slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (stack.isEmpty()) {
                continue;
            }
            if (text.length() > 0) {
                text.append(", ");
            }
            text.append(BuiltInRegistries.ITEM.getKey(stack.getItem())).append('x').append(stack.getCount());
        }
        return text.length() == 0 ? "nothing" : text.toString();
    }

    /** The item ids a recipe asks for, in ingredient order: enough to see what a give was supposed to deliver. */
    private static String wanted(List<Ingredient> ingredients) {
        StringBuilder text = new StringBuilder();
        for (Ingredient ingredient : ingredients) {
            if (text.length() > 0) {
                text.append(", ");
            }
            List<ItemStack> choices = ingredient.items().map(holder -> new ItemStack(holder.value())).toList();
            text.append(choices.isEmpty() ? "empty" : BuiltInRegistries.ITEM.getKey(choices.get(0).getItem()).toString());
        }
        return text.toString();
    }

    static int[] assignIngredients(Container inventory, List<Ingredient> ingredients) {
        int[] assigned = new int[ingredients.size()];
        java.util.Arrays.fill(assigned, -1);
        int slots = Math.min(MAIN_INVENTORY_SIZE, inventory.getContainerSize());
        for (int i = 0; i < ingredients.size(); i++) {
            if (!assign(i, inventory, ingredients, assigned, new boolean[slots])) {
                return null;
            }
        }
        return assigned;
    }

    /** Move an earlier flexible ingredient if it occupies the only slot suitable for this one. */
    private static boolean assign(int ingredient, Container inventory, List<Ingredient> ingredients,
                                  int[] assigned, boolean[] visited) {
        for (int slot = 0; slot < visited.length; slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (visited[slot] || stack.isEmpty() || !ingredients.get(ingredient).test(stack)) {
                continue;
            }
            visited[slot] = true;
            int used = 0;
            for (int allocation : assigned) {
                if (allocation == slot) used++;
            }
            if (used < stack.getCount()) {
                assigned[ingredient] = slot;
                return true;
            }
            for (int other = 0; other < assigned.length; other++) {
                if (assigned[other] == slot && assign(other, inventory, ingredients, assigned, visited)) {
                    assigned[ingredient] = slot;
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean craftingTableNearby(BlockPos center, ServerLevel level) {
        for (BlockPos pos : BlockPos.betweenClosed(
                center.offset(-CRAFTING_TABLE_RADIUS, -2, -CRAFTING_TABLE_RADIUS),
                center.offset(CRAFTING_TABLE_RADIUS, 2, CRAFTING_TABLE_RADIUS))) {
            if (level.hasChunkAt(pos) && level.getBlockState(pos).is(Blocks.CRAFTING_TABLE)) {
                return true;
            }
        }
        return false;
    }

    private static CraftResult failure(String message) {
        return new CraftResult("", 0, false, message);
    }
}
