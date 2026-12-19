package com.rheinmetal.tianshu.mc.tool;

import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.entity.ActionOutcome;
import com.rheinmetal.tianshu.api.game.BlockInteractPort;
import com.rheinmetal.tianshu.api.game.BlockInteractRequest;
import com.rheinmetal.tianshu.api.game.BlockInteractResult;
import com.rheinmetal.tianshu.mc.body.ActionContext;
import com.rheinmetal.tianshu.mc.body.BodyRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.ButtonBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.LeverBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * The 1.21.1 block interaction: performs the same {@code use} the player would, on the server thread.
 *
 * <p>Only harmless blocks are accepted. The switch is the kind of block, not a coordinate or a whitelist of
 * positions, so a door at any position is a door and a furnace is never a door. Range and chunk-load checks keep a
 * call from reaching across dimensions or into unloaded terrain.</p>
 *
 * <p>A body borrows an {@link ActionContext} for the call, because the vanilla use path takes a player; the facade
 * carries the body's position and inventory and is discarded afterwards.</p>
 */
public final class BlockInteractSource implements BlockInteractPort {

    private final MinecraftServer server;
    private final BodyRegistry bodies;

    public BlockInteractSource(MinecraftServer server, BodyRegistry bodies) {
        this.server = server;
        this.bodies = bodies;
    }

    @Override
    public CompletableFuture<BlockInteractResult> interact(String playerId, BlockInteractRequest request) {
        return interact(ActorRef.player(playerId, true), request);
    }

    @Override
    public CompletableFuture<BlockInteractResult> interact(ActorRef actor, BlockInteractRequest request) {
        // Pressing a block has to happen on the server thread, and when the call already arrives there, posting the
        // work back to the same single-threaded executor and waiting for it never completes: the caller is the thread
        // the answer was queued behind.
        return onServerThread(() -> interactNow(actor, request));
    }

    private BlockInteractResult interactNow(ActorRef actor, BlockInteractRequest request) {
        ToolActor holder = ToolActors.resolve(server, actor).orElse(null);
        if (holder == null) {
            return absent(actor);
        }
        ServerLevel level = holder.level();
        BlockPos pos = new BlockPos(request.x(), request.y(), request.z());
        ActionReach.Check reach = ActionReach.block(level, holder.position(), pos,
                ActionReach.BLOCK_ACTION_REACH);
        if (!reach.passed()) {
            return new BlockInteractResult("", false, reach.detail());
        }
        Vec3 center = Vec3.atCenterOf(pos);
        BlockState state = level.getBlockState(pos);
        ResourceLocation id = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        String blockId = id == null ? "" : id.toString();
        if (!isHarmless(state.getBlock())) {
            return new BlockInteractResult(blockId, false,
                    "only buttons, levers, doors, trapdoors and fence gates may be operated");
        }
        ActionContext context = ActionContext.open(server, actor, bodies).orElse(null);
        if (context == null) {
            return absent(actor);
        }
        try (context) {
            boolean body = actor.kind() == ActorRef.Kind.BODY;
            Direction face = body ? Faces.of(null, holder.position(), pos) : Direction.UP;
            BlockHitResult hit = new BlockHitResult(body ? center.relative(face, 0.5D) : center, face, pos, false);
            ActionReports.Capture before = ActionReports.capture(actor, holder);
            InteractionResult outcome = state.useWithoutItem(level, context.player(), hit);
            context.commit();
            boolean operated = outcome.consumesAction();
            String message = operated ? "operated" : "the block did not react";
            return new BlockInteractResult(blockId, operated, message, ActionReports.onBlock(actor,
                    operated ? ActionOutcome.DONE : ActionOutcome.NO_EFFECT, message, before,
                    ActionReports.capture(actor, holder), level, pos, state, List.of()).exact());
        }
    }

    /** Runs the work on the server thread, inline when the call is already there. */
    private <T> CompletableFuture<T> onServerThread(java.util.function.Supplier<T> work) {
        if (server.isSameThread()) {
            try {
                return CompletableFuture.completedFuture(work.get());
            } catch (RuntimeException failed) {
                return CompletableFuture.failedFuture(failed);
            }
        }
        return CompletableFuture.supplyAsync(work::get, server);
    }

    private static BlockInteractResult absent(ActorRef actor) {
        return new BlockInteractResult("", false, actor.kind() == ActorRef.Kind.BODY
                ? "the agent body is not present" : "the player is not online");
    }

    static boolean isHarmless(Block block) {
        return block instanceof ButtonBlock
                || block instanceof LeverBlock
                || block instanceof DoorBlock
                || block instanceof TrapDoorBlock
                || block instanceof FenceGateBlock;
    }
}