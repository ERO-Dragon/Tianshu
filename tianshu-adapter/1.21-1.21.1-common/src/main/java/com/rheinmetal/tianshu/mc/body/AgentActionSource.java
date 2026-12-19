package com.rheinmetal.tianshu.mc.body;

import com.rheinmetal.tianshu.mc.TickAction;
import com.rheinmetal.tianshu.client.tool.BodyOperations;

import com.rheinmetal.tianshu.api.entity.ActionOutcome;
import com.rheinmetal.tianshu.api.entity.ActionWaits;
import com.rheinmetal.tianshu.api.entity.ActionResult;
import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.entity.EntityActionPort;
import com.rheinmetal.tianshu.api.entity.BlockTarget;
import com.rheinmetal.tianshu.api.entity.EntityTarget;
import com.rheinmetal.tianshu.api.assembly.ServerTickPort;
import com.rheinmetal.tianshu.api.assembly.TianshuRuntimePorts;
import com.rheinmetal.tianshu.api.game.DroppedItem;
import com.rheinmetal.tianshu.mc.tool.ActionReports;
import com.rheinmetal.tianshu.mc.tool.ToolActor;
import com.rheinmetal.tianshu.mc.tool.ToolActors;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * The 1.21.1 world actions: break a block, strike an entity.
 *
 * <p>Breaking is progressive, like a player: each server tick adds the block's destroy progress for the equipped
 * item, the tool wears on a successful break, and the call completes only when the block actually breaks — or when the block
 * changes, the body moves out of reach, or the mine times out. Striking stays single-hit; an equipped item adds its
 * attack damage and wears one point per successful strike.</p>
 */
public final class AgentActionSource implements EntityActionPort {

    private static final double REACH_SQUARED = 36.0;
    private static final float BASE_ATTACK_DAMAGE = 1.0F;

    private final MinecraftServer server;
    private final BodyRegistry bodies;

    public AgentActionSource(MinecraftServer server, BodyRegistry bodies) {
        this.server = server;
        this.bodies = bodies;
    }

    @Override
    public CompletableFuture<ActionResult> mine(ActorRef actor, BlockTarget target) {
        var action = new TickAction<ActionResult>(ActionWaits.MINE);
        return action.start(server, () -> startMine(actor, target, action));
    }

    @Override
    public CompletableFuture<ActionResult> attack(ActorRef actor, EntityTarget target) {
        return bodies.supplyOnServer(() -> attackNow(actor, target));
    }

    /** Starts a progressive mine; completes when the block breaks, changes, goes out of reach or times out. */
    private void startMine(ActorRef actor, BlockTarget target, TickAction<ActionResult> result) {
        BodyRegistry.BodyState body = bodies.state(actor.id()).orElse(null);
        if (body == null || !body.loaded()) {
            result.complete(ActionResult.rejected("the agent body is not present"));
            return;
        }
        Entity carrier = body.entity();
        ServerLevel level = body.level();
        String dimension = level.dimension().location().toString();
        if (!dimension.equals(target.dimension())) {
            result.complete(ActionResult.rejected("the target is in another dimension"));
            return;
        }
        BlockPos pos = new BlockPos(target.x(), target.y(), target.z());
        if (!level.hasChunkAt(pos)) {
            result.complete(ActionResult.rejected("that chunk is not loaded"));
            return;
        }
        if (distanceSquared(body.position(), pos) > REACH_SQUARED) {
            result.complete(ActionResult.rejected("the block is out of reach"));
            return;
        }
        BlockState initial = level.getBlockState(pos);
        if (initial.isAir()) {
            result.complete(new ActionResult(ActionOutcome.NO_EFFECT, "there is no block there"));
            return;
        }
        ServerTickPort ticks = TianshuRuntimePorts.find(ServerTickPort.class).orElse(null);
        if (ticks == null) {
            result.complete(ActionResult.rejected("the server does not offer a tick source"));
            return;
        }
        ResourceLocation id = BuiltInRegistries.BLOCK.getKey(initial.getBlock());
        String blockId = id == null ? "" : id.toString();
        int activeSlot = bodies.activeSlot(body.id().toString());
        ToolActor holder = ToolActors.resolve(server, actor).orElse(null);
        ActionReports.Capture before = ActionReports.capture(actor, holder);
        boolean cancelled = BodyOperations.cancelled(actor.id());
        if (cancelled || result.pastDeadline()) {
            ActionOutcome outcome = cancelled ? ActionOutcome.STOPPED : ActionOutcome.TIMED_OUT;
            String detail = cancelled ? "the call was cancelled" : "mining timed out";
            result.complete(new ActionResult(outcome, detail, ActionReports.onBlock(actor, outcome, detail,
                    before, before, level, pos, initial, List.of())));
            return;
        }
        ActionContext context = ActionContext.hand(actor, bodies, activeSlot).orElse(null);
        if (context == null) {
            result.complete(ActionResult.rejected("the agent body is not present"));
            return;
        }
        result.onClose(() -> {
            try (context) {
                level.destroyBlockProgress(carrier.getId(), pos, -1);
            }
        });
        Player player = context.player();
        if (initial.getDestroyProgress(player, level, pos) <= 0.0F) {
            result.complete(ActionResult.rejected("this body cannot break that block"));
            return;
        }
        Runnable step = new Runnable() {
            private double progress = 0.0D;
            private int stage = -1;
            /** Stacks this break put on the ground, captured while they were created. */
            private List<DroppedItem> dropped = List.of();

            @Override
            public void run() {
                if (body.entity() != carrier || carrier.isRemoved()) {
                    finish(ActionOutcome.REJECTED, "the body disappeared");
                    return;
                }
                if (carrier.level() != level) {
                    finish(ActionOutcome.REJECTED, "the target is in another dimension");
                    return;
                }
                if (!level.hasChunkAt(pos)) {
                    finish(ActionOutcome.REJECTED, "that chunk is not loaded");
                    return;
                }
                BlockState current = level.getBlockState(pos);
                if (current != initial) {
                    finish(ActionOutcome.REJECTED, "the block changed");
                    return;
                }
                ItemStack held = activeSlot < 0 ? ItemStack.EMPTY : body.inventory().getItem(activeSlot);
                if (bodies.activeSlot(body.id().toString()) != activeSlot || !ItemStack.matches(held, player.getMainHandItem())) {
                    finish(ActionOutcome.REJECTED, "the equipped item changed");
                    return;
                }
                if (distanceSquared(body.position(), pos) > REACH_SQUARED) {
                    finish(ActionOutcome.REJECTED, "the block is out of reach");
                    return;
                }
                if (BodyOperations.cancelled(actor.id())) {
                    finish(ActionOutcome.STOPPED, "the call was cancelled");
                    return;
                }
                if (result.pastDeadline()) {
                    finish(ActionOutcome.TIMED_OUT, "mining timed out");
                    return;
                }
                // The borrowed player never ticks. Vanilla applies the airborne penalty to its ground state.
                if (player.onGround() != carrier.onGround()) {
                    player.setOnGround(carrier.onGround());
                }
                float added = current.getDestroyProgress(player, level, pos);
                if (added <= 0.0F) {
                    finish(ActionOutcome.REJECTED, "this body cannot break that block");
                    return;
                }
                progress += added;
                if (progress >= 1.0F) {
                    boolean broken = breakBlock(current);
                    finish(broken ? ActionOutcome.DONE : ActionOutcome.NO_EFFECT,
                            broken
                                    ? "broke " + blockId + " at " + dimension + " " + pos.getX() + " "
                                            + pos.getY() + " " + pos.getZ()
                                    : "the block did not break");
                    return;
                }
                if (result.lastTick()) {
                    finish(ActionOutcome.TIMED_OUT, "mining timed out");
                    return;
                }
                // One broadcast per tenth of the way in, not one per tick: the client animates the crack stage.
                int nextStage = (int) (progress * 10.0D);
                if (stage != nextStage) {
                    stage = nextStage;
                    BodyOperations.progress(actor.id(), ActionWaits.MINE, progress);
                    level.destroyBlockProgress(carrier.getId(), pos, nextStage);
                }
                result.next(ticks, this);
            }

            private boolean breakBlock(BlockState state) {
                // Level.destroyBlock's built-in drops use an empty tool, which loses silk touch, fortune and the
                // tool restriction. Take the loot context before removal and drop with the real tool so the block
                // still respects enchantments even when this break consumes the tool's last durability.
                boolean harvest = player.hasCorrectToolForDrops(state);
                ItemStack tool = player.getMainHandItem();
                ItemStack lootTool = harvest ? tool.copy() : ItemStack.EMPTY;
                var blockEntity = state.hasBlockEntity() ? level.getBlockEntity(pos) : null;
                Set<UUID> present = ActionReports.groundIds(level, Vec3.atCenterOf(pos), 2.0D);
                if (!level.destroyBlock(pos, false, carrier)) {
                    return false;
                }
                tool.mineBlock(level, state, pos, player);
                context.commit();
                if (harvest) {
                    Block.dropResources(state, level, pos, blockEntity, carrier, lootTool);
                }
                dropped = ActionReports.newDrops(level, Vec3.atCenterOf(pos), 2.0D, present);
                BodyEvents.blockBroken(body, pos, blockId);
                return true;
            }

            private void finish(ActionOutcome outcome, String detail) {
                ActionReports.Capture after = ActionReports.capture(actor, holder);
                result.complete(new ActionResult(outcome, detail, ActionReports.onBlock(actor, outcome, detail,
                        before, after, level, pos, initial, dropped)));
            }
        };
        result.next(ticks, step);
    }

    private ActionResult attackNow(ActorRef actor, EntityTarget target) {
        BodyRegistry.BodyState body = bodies.state(actor.id()).orElse(null);
        if (body == null || !body.loaded()) {
            return ActionResult.rejected("the agent body is not present");
        }
        if (!(body.entity() instanceof LivingEntity attacker)) {
            return ActionResult.rejected("this body cannot attack");
        }
        UUID id = uuid(target.id());
        if (id == null) {
            return ActionResult.rejected("that is not an entity id");
        }
        if (id.equals(body.entity().getUUID())) {
            return ActionResult.rejected("a body cannot attack itself");
        }
        Entity victim = body.level().getEntity(id);
        if (victim == null || victim.isRemoved()) {
            return ActionResult.rejected("the target entity is not present");
        }
        if (body.position().distanceToSqr(victim.position()) > REACH_SQUARED) {
            return ActionResult.rejected("the target is out of reach");
        }
        ToolActor holder = ToolActors.resolve(server, actor).orElse(null);
        ActionReports.Capture before = ActionReports.capture(actor, holder);
        boolean struck = victim.hurt(victim.level().damageSources().mobAttack(attacker), attackDamageOf(activeItem(body)));
        if (struck) {
            wearActive(body);
        }
        ActionOutcome outcome = struck ? ActionOutcome.DONE : ActionOutcome.NO_EFFECT;
        String detail = struck ? "struck " + id : "the target was not affected";
        return new ActionResult(outcome, detail, ActionReports.exactAfter(actor, holder, before, outcome, detail));
    }

    /** The item in the body's active slot, or empty when nothing is equipped. */
    private ItemStack activeItem(BodyRegistry.BodyState body) {
        int slot = bodies.activeSlot(body.id().toString());
        if (slot < 0 || body.inventory() == null) {
            return ItemStack.EMPTY;
        }
        return body.inventory().getItem(slot);
    }

    /** Base fist damage plus the main-hand attack modifiers of the equipped item. */
    private static float attackDamageOf(ItemStack weapon) {
        if (weapon.isEmpty()) {
            return BASE_ATTACK_DAMAGE;
        }
        float[] bonus = {0.0F};
        weapon.forEachModifier(EquipmentSlot.MAINHAND, (attribute, modifier) -> {
            if (attribute.value() == Attributes.ATTACK_DAMAGE.value()) {
                bonus[0] += (float) modifier.amount();
            }
        });
        return BASE_ATTACK_DAMAGE + bonus[0];
    }

    /** Wears the equipped item by one point; a carrier without a living body simply has nothing to wear. */
    private void wearActive(BodyRegistry.BodyState body) {
        if (!(body.entity() instanceof LivingEntity living)) {
            return;
        }
        ItemStack weapon = activeItem(body);
        if (!weapon.isEmpty()) {
            weapon.hurtAndBreak(1, living, EquipmentSlot.MAINHAND);
        }
    }

    private static UUID uuid(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException notAUuid) {
            return null;
        }
    }

    private static double distanceSquared(Vec3 from, BlockPos pos) {
        double dx = from.x - (pos.getX() + 0.5);
        double dy = from.y - (pos.getY() + 0.5);
        double dz = from.z - (pos.getZ() + 0.5);
        return dx * dx + dy * dy + dz * dz;
    }

}
