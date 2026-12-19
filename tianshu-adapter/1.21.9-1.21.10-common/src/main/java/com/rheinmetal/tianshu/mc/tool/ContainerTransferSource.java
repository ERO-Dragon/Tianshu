package com.rheinmetal.tianshu.mc.tool;

import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.entity.ActionOutcome;
import com.rheinmetal.tianshu.api.game.ContainerTransferPort;
import com.rheinmetal.tianshu.api.game.ContainerTransferRequest;
import com.rheinmetal.tianshu.api.game.ContainerTransferResult;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

import java.util.concurrent.CompletableFuture;

/**
 * Transfers items between one block-side slot and one actor slot, as the requesting actor.
 *
 * <p>Both sides are {@link ItemStore}s. That is what makes a vanilla chest and a modded machine's item handler the same
 * operation: before the store existed, the block side was read through {@code Container} only, so a machine exposing
 * nothing but a loader item handler could not be moved into at all — it was refused as "not a container".</p>
 *
 * <p>Slot numbers are the ones {@code container.inspect} reports, because both sides resolve the block through
 * {@link ItemStores}: two resolutions that disagreed would let a caller move items into a slot it was never shown.</p>
 *
 * <p>The operation checks both stores' accepted counts before committing. A slot holding a different item is refused
 * rather than overwritten.</p>
 */
public final class ContainerTransferSource implements ContainerTransferPort {

    private static final double MAX_DISTANCE_SQUARED = 36.0;
    private static final int MAIN_INVENTORY_SIZE = 36;

    private final MinecraftServer server;
    private final BlockStorageProbe probe;

    public ContainerTransferSource(MinecraftServer server, BlockStorageProbe probe) {
        this.server = server;
        this.probe = probe == null ? BlockStorageProbe.NONE : probe;
    }

    @Override
    @Deprecated
    public CompletableFuture<ContainerTransferResult> transfer(String playerId, ContainerTransferRequest request) {
        return transfer(ActorRef.player(playerId, false), request);
    }

    @Override
    public CompletableFuture<ContainerTransferResult> transfer(ActorRef actor, ContainerTransferRequest request) {
        return CompletableFuture.supplyAsync(() -> {
            ToolActor holder = ToolActors.resolve(server, actor).orElse(null);
            ActionReports.Capture before = ActionReports.capture(actor, holder);
            ContainerTransferResult result = transferNow(actor, request);
            return result.withReport(ActionReports.exactAfter(actor, holder, before,
                    result.moved() > 0 ? ActionOutcome.DONE : ActionOutcome.NO_EFFECT, result.message()));
        }, server);
    }

    private ContainerTransferResult transferNow(ActorRef actor, ContainerTransferRequest request) {
        ToolActor holder = ToolActors.resolve(server, actor).orElse(null);
        if (holder == null) {
            return failure(actor.kind() == ActorRef.Kind.BODY
                    ? "the agent body is not present"
                    : "the player is not online");
        }
        Container inventory = holder.inventory();
        if (inventory == null) {
            return failure("that agent body has no inventory");
        }
        BlockPos pos = new BlockPos(request.x(), request.y(), request.z());
        if (!holder.level().hasChunkAt(pos)) {
            return failure("that chunk is not loaded");
        }
        if (distanceSquared(holder.position(), pos) > MAX_DISTANCE_SQUARED) {
            return failure("the container is out of reach");
        }
        ItemStore block = ItemStores.of(holder.level(), pos, probe);
        return move(inventory, block, request);
    }

    /**
     * The slot checks and the settlement, shared with the game tests that drive one transfer directly.
     *
     * <p>Split out so a test can exercise the same code without a player, a level and a reach check.</p>
     */
    static ContainerTransferResult move(Container inventory, ItemStore block, ContainerTransferRequest request) {
        if (block.size() <= 0) {
            return failure("that block is not a container");
        }
        if (request.containerSlot() < 0 || request.containerSlot() >= block.size()
                || request.playerSlot() < 0 || request.playerSlot() >= MAIN_INVENTORY_SIZE) {
            return failure("that slot does not exist");
        }
        ItemStore actorStore = new ContainerStore(inventory);
        ItemStore source = request.toPlayer() ? block : actorStore;
        int sourceSlot = request.toPlayer() ? request.containerSlot() : request.playerSlot();
        ItemStore target = request.toPlayer() ? actorStore : block;
        int targetSlot = request.toPlayer() ? request.playerSlot() : request.containerSlot();
        ItemStoreTransfer.Outcome outcome = ItemStoreTransfer.move(
                source, sourceSlot, target, targetSlot, request.count());
        if (outcome.succeeded()) {
            return success(outcome.stack(), outcome.moved());
        }
        return failure(failureMessage(outcome.refusal(), request.toPlayer()));
    }

    private static String failureMessage(ItemStoreTransfer.Refusal refusal, boolean toPlayer) {
        return switch (refusal) {
            case EMPTY_SOURCE -> toPlayer ? "the container slot is empty" : "the actor slot is empty";
            case DIFFERENT_ITEM -> toPlayer
                    ? "the actor slot cannot accept that item"
                    : "the container slot holds a different item";
            case TARGET_REJECTED -> toPlayer
                    ? "the actor slot cannot accept that item"
                    : "the container slot is full";
            case STORE_REJECTED -> "a storage operation refused the transfer";
        };
    }

    private static double distanceSquared(Vec3 from, BlockPos pos) {
        double dx = from.x - (pos.getX() + 0.5);
        double dy = from.y - (pos.getY() + 0.5);
        double dz = from.z - (pos.getZ() + 0.5);
        return dx * dx + dy * dy + dz * dz;
    }

    private static ContainerTransferResult success(ItemStack stack, int moved) {
        String itemId = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        return new ContainerTransferResult(itemId, moved, "moved " + moved);
    }

    private static ContainerTransferResult failure(String message) {
        return new ContainerTransferResult("", 0, message);
    }
}
