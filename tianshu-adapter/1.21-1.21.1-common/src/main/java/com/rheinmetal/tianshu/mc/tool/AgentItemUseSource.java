package com.rheinmetal.tianshu.mc.tool;

import com.rheinmetal.tianshu.mc.TickAction;

import com.rheinmetal.tianshu.api.entity.ActionOutcome;
import com.rheinmetal.tianshu.api.entity.ActionWaits;
import com.rheinmetal.tianshu.api.entity.ActionResult;
import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.entity.EntityItemUsePort;
import com.rheinmetal.tianshu.api.entity.BlockFace;
import com.rheinmetal.tianshu.api.entity.BlockTarget;
import com.rheinmetal.tianshu.api.entity.ItemUseTarget;
import com.rheinmetal.tianshu.api.assembly.ServerTickPort;
import com.rheinmetal.tianshu.api.assembly.TianshuRuntimePorts;
import com.rheinmetal.tianshu.mc.body.ActionContext;
import com.rheinmetal.tianshu.mc.body.BodyRegistry;
import com.rheinmetal.tianshu.client.tool.BodyOperations;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Uses the item in the body's active slot through the action player: {@code useOn} for a block face, {@code use}
 * for the air/self path, and a bounded held-use session for items that start one.
 *
 * <p>The session mirrors vanilla's shape without ticking the facade player: it calls {@code onUseTick} each server
 * tick, then finishes the item at the end of its duration or releases it at the requested hold. A shield has no
 * finish or release effect, so a held session on it reports {@code NO_EFFECT} rather than pretending.</p>
 */
public final class AgentItemUseSource implements EntityItemUsePort {

    private static final double REACH_SQUARED = 36.0;
    private static final int BOW_LIKE_DURATION = 72_000;
    private static final int DEFAULT_BOW_HOLD_TICKS = 20;

    private final MinecraftServer server;
    private final BodyRegistry bodies;

    public AgentItemUseSource(MinecraftServer server, BodyRegistry bodies) {
        this.server = server;
        this.bodies = bodies;
    }

    @Override
    public CompletableFuture<ActionResult> use(ActorRef actor, ItemUseTarget target, int holdTicks) {
        var action = new TickAction<ActionResult>(ActionWaits.ITEM_USE);
        return action.start(server, () -> start(actor, target, Math.max(0, holdTicks), action));
    }

    private void start(ActorRef actor, ItemUseTarget target, int holdTicks, TickAction<ActionResult> result) {
        BodyRegistry.BodyState body = bodies.state(actor.id()).orElse(null);
        if (body == null || !body.loaded()) {
            result.complete(ActionResult.rejected("the agent body is not present"));
            return;
        }
        ServerLevel level = body.level();
        int slot = bodies.activeSlot(body.id().toString());
        if (slot < 0 || body.inventory() == null || body.inventory().getItem(slot).isEmpty()) {
            result.complete(ActionResult.rejected("nothing is equipped in the active slot"));
            return;
        }
        BlockTarget block = null;
        BlockFace face = null;
        if (target instanceof ItemUseTarget.Block blockTarget) {
            block = blockTarget.block();
            face = blockTarget.face();
            if (!level.dimension().location().toString().equals(block.dimension())) {
                result.complete(ActionResult.rejected("the target is in another dimension"));
                return;
            }
            BlockPos pos = new BlockPos(block.x(), block.y(), block.z());
            if (!level.hasChunkAt(pos)) {
                result.complete(ActionResult.rejected("that chunk is not loaded"));
                return;
            }
            if (!(distanceSquared(body.position(), pos) <= REACH_SQUARED)) {
                result.complete(ActionResult.rejected("the block is out of reach"));
                return;
            }
        }
        ToolActor holder = ToolActors.resolve(server, actor).orElse(null);
        ActionReports.Capture before = ActionReports.capture(actor, holder);
        boolean cancelled = BodyOperations.cancelled(actor.id());
        if (cancelled || result.pastDeadline()) {
            ActionOutcome outcome = cancelled ? ActionOutcome.STOPPED : ActionOutcome.TIMED_OUT;
            String detail = cancelled ? "the call was cancelled" : "the use timed out";
            result.complete(new ActionResult(outcome, detail, ActionReports.after(actor, holder, before, outcome, detail)));
            return;
        }
        ActionContext context = ActionContext.hand(actor, bodies, slot).orElse(null);
        if (context == null) {
            result.complete(ActionResult.rejected("the agent body is not present"));
            return;
        }
        result.onClose(() -> {
            try (context) {
                if (context.player().isUsingItem()) {
                    context.player().stopUsingItem();
                }
            }
        });
        var player = context.player();
        ItemStack hand = player.getMainHandItem();
        String itemId = itemId(hand);
        if (block != null) {
            BlockPos pos = new BlockPos(block.x(), block.y(), block.z());
            Direction direction = Faces.of(face, player.position(), pos);
            BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(pos), direction, pos, false);
            var initial = level.getBlockState(pos);
            InteractionResult outcome = hand.useOn(new UseOnContext(player, InteractionHand.MAIN_HAND, hit));
            context.commit();
            ActionOutcome state = outcome.consumesAction() ? ActionOutcome.DONE : ActionOutcome.NO_EFFECT;
            String detail = outcome.consumesAction() ? "used " + itemId : "nothing happened";
            result.complete(new ActionResult(state, detail, ActionReports.onBlock(actor, state, detail, before,
                    ActionReports.capture(actor, holder), level, pos, initial, List.of()).exact()));
            return;
        }
        InteractionResultHolder<ItemStack> used = hand.use(level, player, InteractionHand.MAIN_HAND);
        player.setItemInHand(InteractionHand.MAIN_HAND, used.getObject());
        if (!player.isUsingItem()) {
            context.commit();
            ActionOutcome state = used.getResult().consumesAction() ? ActionOutcome.DONE : ActionOutcome.NO_EFFECT;
            String detail = used.getResult().consumesAction() ? "used " + itemId : "nothing happened";
            result.complete(new ActionResult(state, detail, ActionReports.exactAfter(actor, holder, before, state, detail)));
            return;
        }
        startHeldUse(actor, body, context, slot, itemId, holdTicks, result, holder, before);
    }

    private void startHeldUse(ActorRef actor, BodyRegistry.BodyState body, ActionContext context, int slot,
                              String itemId, int holdTicks, TickAction<ActionResult> result,
                              ToolActor holder, ActionReports.Capture reportBefore) {
        var player = context.player();
        ServerLevel level = body.level();
        Entity carrier = body.entity();
        String actorId = body.id().toString();
        ServerTickPort ticks = TianshuRuntimePorts.find(ServerTickPort.class).orElse(null);
        if (ticks == null) {
            result.complete(ActionResult.rejected("the server does not offer a tick source"));
            return;
        }
        ItemStack equipped = body.inventory().getItem(slot).copy();
        ItemStack before = player.getUseItem().copy();
        int duration = player.getUseItem().getUseDuration(player);
        if (duration <= 0) {
            result.complete(ActionResult.rejected("this item has no usable duration"));
            return;
        }
        int hold = holdTicks > 0
                ? Math.min(holdTicks, duration)
                : (duration >= BOW_LIKE_DURATION ? DEFAULT_BOW_HOLD_TICKS : duration);
        Runnable step = new Runnable() {
            private int remaining = duration;

            @Override
            public void run() {
                if (!body.loaded() || body.entity() != carrier || carrier.level() != level) {
                    end(ActionOutcome.REJECTED, "the body disappeared");
                    return;
                }
                if (bodies.activeSlot(actorId) != slot || !ItemStack.matches(body.inventory().getItem(slot), equipped)) {
                    end(ActionOutcome.REJECTED, "the equipped item changed");
                    return;
                }
                if (BodyOperations.cancelled(actorId)) {
                    finish(ActionOutcome.STOPPED, "the call was cancelled");
                    return;
                }
                if (!player.isUsingItem()) {
                    finish(ActionOutcome.NO_EFFECT, "the use ended early");
                    return;
                }
                if (result.pastDeadline()) {
                    finish(ActionOutcome.TIMED_OUT, "the use timed out");
                    return;
                }
                player.getUseItem().onUseTick(level, player, remaining);
                remaining--;
                BodyOperations.progress(actorId, ActionWaits.ITEM_USE, (double) result.elapsedTicks() / hold);
                if (remaining <= 0) {
                    ItemStack after = player.getUseItem().finishUsingItem(level, player);
                    player.setItemInHand(InteractionHand.MAIN_HAND, after);
                    finish(after.isEmpty() || !ItemStack.matches(after, before)
                            ? ActionOutcome.DONE : ActionOutcome.NO_EFFECT, "finished " + itemId);
                    return;
                }
                if (result.elapsedTicks() >= hold) {
                    player.getUseItem().releaseUsing(level, player, remaining);
                    boolean released = !ItemStack.matches(player.getMainHandItem(), before);
                    finish(released ? ActionOutcome.DONE : ActionOutcome.NO_EFFECT, "released " + itemId);
                    return;
                }
                if (result.lastTick()) {
                    finish(ActionOutcome.TIMED_OUT, "the use timed out");
                    return;
                }
                result.next(ticks, this);
            }

            private void finish(ActionOutcome outcome, String detail) {
                context.commit();
                end(outcome, detail);
            }

            private void end(ActionOutcome outcome, String detail) {
                result.complete(new ActionResult(outcome, detail,
                        ActionReports.after(actor, holder, reportBefore, outcome, detail)));
            }
        };
        result.next(ticks, step);
    }

    private static String itemId(ItemStack stack) {
        ResourceLocation key = BuiltInRegistries.ITEM.getKey(stack.getItem());
        return key == null ? "" : key.toString();
    }

    private static double distanceSquared(Vec3 from, BlockPos pos) {
        double dx = pos.getX() + 0.5D - from.x;
        double dy = pos.getY() + 0.5D - from.y;
        double dz = pos.getZ() + 0.5D - from.z;
        return dx * dx + dy * dy + dz * dz;
    }
}
