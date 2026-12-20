package com.rheinmetal.tianshu.mc.tool;

import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.entity.ActionOutcome;
import com.rheinmetal.tianshu.api.game.BlockMachinePort;
import com.rheinmetal.tianshu.api.game.ContainerTransferRequest;
import com.rheinmetal.tianshu.api.game.MachineOpRequest;
import com.rheinmetal.tianshu.api.game.MachineOpResult;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlastFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.SmokerBlockEntity;
import net.minecraft.world.phys.Vec3;

import java.util.concurrent.CompletableFuture;

/**
 * Machine operations for the furnace family.
 *
 * <p>Each operation only touches the slot it names and only after checking that the item belongs there: fuel must
 * be fuel, input must have a smelting recipe, and the result slot must have something to take. Any other block
 * entity is refused with a reason.</p>
 *
 * <p>A player and an agent body follow the same rules; only the 36-slot store behind {@code playerSlot} differs.</p>
 */
public final class BlockMachineSource implements BlockMachinePort {

    private static final double MAX_DISTANCE_SQUARED = 36.0;
    private static final int SLOT_INPUT = 0;
    private static final int SLOT_FUEL = 1;
    private static final int SLOT_RESULT = 2;

    private final MinecraftServer server;

    public BlockMachineSource(MinecraftServer server) {
        this.server = server;
    }

    @Override
    @Deprecated
    public CompletableFuture<MachineOpResult> operate(String playerId, MachineOpRequest request) {
        return operate(ActorRef.player(playerId, false), request);
    }

    @Override
    public CompletableFuture<MachineOpResult> operate(ActorRef actor, MachineOpRequest request) {
        return CompletableFuture.supplyAsync(() -> {
            ToolActor holder = ToolActors.resolve(server, actor).orElse(null);
            ActionReports.Capture before = ActionReports.capture(actor, holder);
            MachineOpResult result = operateNow(actor, request);
            return result.withReport(ActionReports.exactAfter(actor, holder, before,
                    result.moved() > 0 ? ActionOutcome.DONE : ActionOutcome.NO_EFFECT, result.message()));
        }, server);
    }

    private MachineOpResult operateNow(ActorRef actor, MachineOpRequest request) {
        ToolActor holder = ToolActors.resolve(server, actor).orElse(null);
        if (holder == null) {
            return failure("", request, actor.kind() == ActorRef.Kind.BODY
                    ? "the agent body is not present"
                    : "the player is not online");
        }
        Container inventory = holder.inventory();
        if (inventory == null) {
            return failure("", request, "that agent body has no inventory");
        }
        ServerLevel level = holder.level();
        BlockPos pos = new BlockPos(request.x(), request.y(), request.z());
        if (!level.hasChunkAt(pos)) {
            return failure("", request, "that chunk is not loaded");
        }
        if (distanceSquared(holder.position(), pos) > MAX_DISTANCE_SQUARED) {
            return failure("", request, "the machine is out of reach");
        }
        BlockEntity blockEntity = level.getBlockEntity(pos);
        ResourceLocation machineId = BuiltInRegistries.BLOCK.getKey(level.getBlockState(pos).getBlock());
        String machine = machineId == null ? "" : machineId.toString();
        if (!(blockEntity instanceof AbstractFurnaceBlockEntity furnace)) {
            return failure(machine, request, "only furnace-family machines are supported");
        }
        MachineOpResult outcome = switch (request.operation()) {
            case "insert_fuel" -> insert(inventory, level, furnace, SLOT_FUEL, machine, request);
            case "insert_input" -> insert(inventory, level, furnace, SLOT_INPUT, machine, request);
            case "take_output" -> takeOutput(inventory, furnace, machine, request);
            default -> failure(machine, request, "unknown operation");
        };
        if (outcome.moved() > 0) {
            // Items moved into or out of the actor's inventory: the player has to be told, or the change stays
            // invisible on their screen until an inventory screen happens to refresh.
            InventorySync.inventoryChanged(holder);
        }
        return outcome;
    }

    static MachineOpResult insert(Container inventory, ServerLevel level, AbstractFurnaceBlockEntity furnace,
                                  int slot, String machine, MachineOpRequest request) {
        ItemStack source = inventory.getItem(request.playerSlot());
        if (source.isEmpty()) {
            return failure(machine, request, "the actor slot is empty");
        }
        if (slot == SLOT_FUEL && !AbstractFurnaceBlockEntity.isFuel(source)) {
            return failure(machine, request, "that item is not a fuel");
        }
        if (slot == SLOT_INPUT && !hasRecipe(level, furnace, source)) {
            return failure(machine, request, "that item has no smelting recipe for this furnace");
        }
        if (!furnace.canPlaceItem(slot, source)) {
            return failure(machine, request, slot == SLOT_FUEL
                    ? "that item cannot go in the fuel slot" : "that item cannot go in the input slot");
        }
        // Use the same two-slot commit as container transfers, including stack limits and rollback on a refused write.
        var transfer = new ContainerTransferRequest(request.x(), request.y(), request.z(), slot,
                request.playerSlot(), source.getCount(), false);
        var result = ContainerTransferSource.move(inventory, new ContainerStore(furnace), transfer);
        if (result.moved() <= 0) {
            return failure(machine, request, result.message());
        }
        return new MachineOpResult(machine, request.operation(), result.itemId(), result.moved(), "inserted");
    }

    private static MachineOpResult takeOutput(Container inventory, AbstractFurnaceBlockEntity furnace, String machine,
                                              MachineOpRequest request) {
        ItemStack result = furnace.getItem(SLOT_RESULT);
        if (result.isEmpty()) {
            return failure(machine, request, "there is nothing to take");
        }
        int moved = Inventories.add(inventory, result, InventorySnapshots.MAIN_SLOTS);
        if (moved <= 0) {
            return failure(machine, request, "the actor's inventory is full");
        }
        String item = itemId(result);
        result.shrink(moved);
        furnace.setChanged();
        return new MachineOpResult(machine, request.operation(), item, moved, "taken");
    }

    private static boolean hasRecipe(ServerLevel level, AbstractFurnaceBlockEntity furnace, ItemStack source) {
        return level.getRecipeManager()
                .getRecipeFor(recipeType(furnace), new SimpleContainer(source), level)
                .isPresent();
    }

    private static RecipeType<? extends AbstractCookingRecipe> recipeType(AbstractFurnaceBlockEntity furnace) {
        if (furnace instanceof BlastFurnaceBlockEntity) {
            return RecipeType.BLASTING;
        }
        if (furnace instanceof SmokerBlockEntity) {
            return RecipeType.SMOKING;
        }
        return RecipeType.SMELTING;
    }

    private static double distanceSquared(Vec3 from, BlockPos pos) {
        double dx = from.x - (pos.getX() + 0.5);
        double dy = from.y - (pos.getY() + 0.5);
        double dz = from.z - (pos.getZ() + 0.5);
        return dx * dx + dy * dy + dz * dz;
    }

    private static String itemId(ItemStack stack) {
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(stack.getItem());
        return id == null ? "" : id.toString();
    }

    private static MachineOpResult failure(String machine, MachineOpRequest request, String message) {
        return new MachineOpResult(machine, request.operation(), "", 0, message);
    }
}
