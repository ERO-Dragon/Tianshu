package com.rheinmetal.tianshu.mc.tool;

import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.entity.ActionOutcome;
import com.rheinmetal.tianshu.api.game.BlockPlacePort;
import com.rheinmetal.tianshu.api.game.BlockPlaceRequest;
import com.rheinmetal.tianshu.api.game.BlockPlaceResult;
import com.rheinmetal.tianshu.mc.body.ActionContext;
import com.rheinmetal.tianshu.mc.body.BodyEvents;
import com.rheinmetal.tianshu.mc.body.BodyRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * The 1.21.1 placement: finds the item in the actor's inventory and runs vanilla {@link BlockItem#useOn}, so
 * orientation, waterlogging, block entities and item consumption are the game's own.
 *
 * <p>A body borrows an {@link ActionContext}: the facade carries the body's position, rotation and inventory, and
 * disappears when the call ends. Placement is refused before that facade is built when the actor has no inventory
 * or the item is missing.</p>
 */
public final class BlockPlaceSource implements BlockPlacePort {

    private static final int MAIN_SLOTS = 36;
    private static final int HOTBAR_SLOTS = 9;

    private final MinecraftServer server;
    private final BodyRegistry bodies;

    public BlockPlaceSource(MinecraftServer server, BodyRegistry bodies) {
        this.server = server;
        this.bodies = bodies;
    }

    @Override
    public CompletableFuture<BlockPlaceResult> place(ActorRef actor, BlockPlaceRequest request) {
        return bodies.supplyOnServer(() -> placeNow(actor, request));
    }

    private BlockPlaceResult placeNow(ActorRef actor, BlockPlaceRequest request) {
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
        ActionReach.Check reach = ActionReach.block(holder.level(), holder.position(), pos,
                ActionReach.BLOCK_PLACE_REACH);
        if (!reach.passed()) {
            return failure(reach.detail());
        }
        int slot = findPlaceableSlot(inventory, request.itemId());
        if (slot < 0) {
            return failure("the actor has no " + request.itemId());
        }
        if (!(inventory.getItem(slot).getItem() instanceof BlockItem)) {
            return failure("that item cannot be placed");
        }
        Direction face = Faces.of(request.face(), holder.position(), pos);
        ActionContext context = ActionContext.open(server, actor, bodies).orElse(null);
        if (context == null) {
            return failure(actor.kind() == ActorRef.Kind.BODY
                    ? "the agent body is not present"
                    : "the player is not online");
        }
        try (context) {
            ActionReports.Capture beforeCapture = ActionReports.capture(actor, holder);
            // A block is placed with what the hand holds, and a hand only ever holds a hotbar slot. A stack that
            // arrived in the main inventory - a pickup lands wherever the inventory finds room - is moved into the
            // body's own hotbar and selected, which is exactly what a player does before placing; otherwise vanilla
            // reads an empty main hand and reports that the placement did nothing.
            int held = intoHand(context, slot);
            ItemStack working = context.inventory().getItem(held);
            if (!(working.getItem() instanceof BlockItem blockItem)) {
                return failure("that item cannot be placed");
            }
            BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(pos).relative(face, 0.5D), face, pos, false);
            BlockPlaceContext placeContext = new BlockPlaceContext(context.player(), InteractionHand.MAIN_HAND,
                    working, hit);

            BlockPos placed = placeContext.getClickedPos();
            if (!holder.level().hasChunkAt(placed)) {
                return failure("that chunk is not loaded");
            }
            BlockState before = holder.level().getBlockState(placed);
            InteractionResult outcome = blockItem.useOn(placeContext);
            context.commit();
            BlockState state = holder.level().hasChunkAt(placed) ? holder.level().getBlockState(placed) : null;
            Placement placement = placement(placed, before, state, outcome);
            BlockPlaceResult result = placement.result();
            if (actor.kind() == ActorRef.Kind.BODY && result.placed()) {
                BodyEvents.blockPlaced(holder.living(), placed, result.blockId());
            }
            return result.withReport(ActionReports.onBlock(actor,
                    placement.actionOutcome(), result.message(), beforeCapture,
                    ActionReports.capture(actor, holder), placed, before, state, List.of()).exact());
        }
    }

    record Placement(BlockPlaceResult result, ActionOutcome actionOutcome) {
    }

    static Placement placement(BlockPos placed, BlockState before, BlockState state, InteractionResult outcome) {
        if (state == null) {
            return new Placement(failure("that chunk is not loaded"), ActionOutcome.FAILED);
        }
        if (state != before) {
            Identifier id = BuiltInRegistries.BLOCK.getKey(state.getBlock());
            return new Placement(new BlockPlaceResult(id == null ? "" : id.toString(),
                    placed.getX(), placed.getY(), placed.getZ(), true, "placed"), ActionOutcome.DONE);
        }
        if (outcome == InteractionResult.FAIL) {
            return new Placement(failure("the placement had no effect"), ActionOutcome.FAILED);
        }
        String message = outcome.consumesAction()
                ? "the item was used but no block appeared at the target"
                : "the placement had no effect";
        return new Placement(failure(message), ActionOutcome.NO_EFFECT);
    }

    /** The slot the stack has to be in for vanilla to see it in the main hand: a hotbar slot, selected. */
    private static int intoHand(ActionContext context, int slot) {
        var inventory = context.inventory();
        int hotbar = slot;
        if (slot >= HOTBAR_SLOTS) {
            hotbar = 0;
            ItemStack displaced = inventory.getItem(hotbar);
            ItemStack moved = inventory.getItem(slot);
            inventory.setItem(hotbar, moved);
            inventory.setItem(slot, displaced);
        }
        inventory.setSelectedSlot(hotbar);
        return hotbar;
    }

    /**
     * The slots a place may take the item from: the main inventory, which is what vanilla lets a player swap into its
     * hand. Armour and the off hand are not place sources, so a caller that asks "can this be placed" has to use this
     * same rule or it will promise a place that the place itself then refuses.
     */
    static int findPlaceableSlot(Container inventory, String itemId) {
        for (int slot = 0; slot < MAIN_SLOTS; slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (stack.isEmpty()) {
                continue;
            }
            Identifier id = BuiltInRegistries.ITEM.getKey(stack.getItem());
            if (id != null && id.toString().equals(itemId)) {
                return slot;
            }
        }
        return -1;
    }

    private static BlockPlaceResult failure(String message) {
        return new BlockPlaceResult("", 0, 0, 0, false, message);
    }
}
