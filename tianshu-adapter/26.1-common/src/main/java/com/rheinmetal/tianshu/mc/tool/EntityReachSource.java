package com.rheinmetal.tianshu.mc.tool;

import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.entity.BodyFailure;
import com.rheinmetal.tianshu.api.entity.EntityActors;
import com.rheinmetal.tianshu.api.entity.EntityReachPort;
import com.rheinmetal.tianshu.api.entity.EntityReachRequest;
import com.rheinmetal.tianshu.api.entity.EntityReachResult;
import com.rheinmetal.tianshu.mc.body.ActionContext;
import com.rheinmetal.tianshu.mc.body.BodyRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** 1.21.1 action preflight, evaluated on the server thread without changing world state. */
public final class EntityReachSource implements EntityReachPort {

    private static final float NO_TOOL = 0.0F;

    private final MinecraftServer server;
    private final BodyRegistry bodies;

    public EntityReachSource(MinecraftServer server, BodyRegistry bodies) {
        this.server = server;
        this.bodies = bodies;
    }

    @Override
    public CompletableFuture<EntityReachResult> check(ActorRef actor, EntityReachRequest request) {
        return CompletableFuture.supplyAsync(() -> checkNow(actor, request), server);
    }

    private EntityReachResult checkNow(ActorRef actor, EntityReachRequest request) {
        if (actor.kind() != ActorRef.Kind.BODY) {
            throw BodyFailure.BODY_REQUIRED.exception();
        }
        EntityActors.checkAccess(actor.caller(), actor.id()).ifPresent(error -> { throw error; });
        BodyRegistry.BodyState body = bodies.state(actor.id()).orElse(null);
        if (body == null || !body.loaded()) {
            double maximumDistance = maximumDistance(request);
            return result(EntityReachResult.Code.BODY_UNAVAILABLE, "the body is not present", "", null,
                    maximumDistance);
        }
        ServerLevel level = body.level();
        Vec3 origin = body.position();
        return switch (request.action()) {
            case MINE -> mine(actor, body, level, origin, request);
            case ATTACK -> attack(body, level, origin, request);
            case PLACE -> place(actor, body, level, origin, request);
            case INTERACT -> interact(level, origin, request);
        };
    }

    private EntityReachResult mine(ActorRef actor, BodyRegistry.BodyState body, ServerLevel level, Vec3 origin,
                                   EntityReachRequest request) {
        if (!sameDimension(level, request.block().dimension())) {
            return result(level, EntityReachResult.Code.WRONG_DIMENSION, "the block is in another dimension", null,
                    ActionReach.BLOCK_ACTION_REACH);
        }
        BlockPos pos = new BlockPos(request.block().x(), request.block().y(), request.block().z());
        ActionReach.Check reach = ActionReach.block(level, origin, pos, ActionReach.BLOCK_ACTION_REACH);
        if (!reach.passed()) {
            return ActionReach.result(level, reach);
        }
        BlockState state = level.getBlockState(pos);
        if (state.isAir()) {
            return result(level, EntityReachResult.Code.TARGET_MISSING, "there is no block at the target", reach.distance(), ActionReach.BLOCK_ACTION_REACH);
        }
        int activeSlot = bodies.activeSlot(body.id().toString());
        ActionContext context = ActionContext.hand(actor, bodies, activeSlot).orElse(null);
        if (context == null) {
            return result(level, EntityReachResult.Code.ACTION_UNAVAILABLE, "this body cannot perform mining", reach.distance(), ActionReach.BLOCK_ACTION_REACH);
        }
        try (context) {
            if (state.getDestroyProgress(context.player(), level, pos) <= NO_TOOL) {
                return result(level, EntityReachResult.Code.ACTION_NOT_POSSIBLE,
                        "this body cannot break the target block", reach.distance(), ActionReach.BLOCK_ACTION_REACH);
            }
        }
        return ActionReach.result(level, reach);
    }

    private EntityReachResult attack(BodyRegistry.BodyState body, ServerLevel level, Vec3 origin,
                                     EntityReachRequest request) {
        if (!(body.entity() instanceof LivingEntity)) {
            return result(level, EntityReachResult.Code.ACTION_UNAVAILABLE, "this body cannot attack", null,
                    ActionReach.BLOCK_ACTION_REACH);
        }
        UUID id;
        try {
            id = UUID.fromString(request.entity().id());
        } catch (IllegalArgumentException invalid) {
            return result(level, EntityReachResult.Code.INVALID_TARGET, "the target is not a valid entity UUID", null,
                    ActionReach.BLOCK_ACTION_REACH);
        }
        if (id.equals(body.entity().getUUID())) {
            return result(level, EntityReachResult.Code.INVALID_TARGET, "a body cannot attack itself", 0.0D,
                    ActionReach.BLOCK_ACTION_REACH);
        }
        Entity target = level.getEntity(id);
        ActionReach.Check reach = ActionReach.entity(level, origin, target, ActionReach.BLOCK_ACTION_REACH);
        return ActionReach.result(level, reach);
    }

    private EntityReachResult place(ActorRef actor, BodyRegistry.BodyState body, ServerLevel level, Vec3 origin,
                                    EntityReachRequest request) {
        if (!sameDimension(level, request.block().dimension())) {
            return result(level, EntityReachResult.Code.WRONG_DIMENSION, "the block is in another dimension", null,
                    ActionReach.BLOCK_PLACE_REACH);
        }
        BlockPos pos = new BlockPos(request.block().x(), request.block().y(), request.block().z());
        ActionReach.Check reach = ActionReach.block(level, origin, pos, ActionReach.BLOCK_PLACE_REACH);
        if (!reach.passed()) {
            return ActionReach.result(level, reach);
        }
        if (body.inventory() == null) {
            return result(level, EntityReachResult.Code.ACTION_UNAVAILABLE, "the body has no inventory", reach.distance(),
                    ActionReach.BLOCK_PLACE_REACH);
        }
        ItemStack stack = findItem(body, request.itemId());
        if (stack.isEmpty()) {
            Identifier itemId = Identifier.tryParse(request.itemId());
            boolean registered = itemId != null && BuiltInRegistries.ITEM.containsKey(itemId);
            return result(level, registered ? EntityReachResult.Code.ITEM_MISSING : EntityReachResult.Code.INVALID_ITEM,
                    registered ? "the body does not have the requested item" : "the item id is not registered",
                    reach.distance(), ActionReach.BLOCK_PLACE_REACH);
        }
        if (!(stack.getItem() instanceof BlockItem)) {
            return result(level, EntityReachResult.Code.INVALID_ITEM, "the item cannot place a block", reach.distance(),
                    ActionReach.BLOCK_PLACE_REACH);
        }
        return ActionReach.result(level, reach);
    }

    private static double maximumDistance(EntityReachRequest request) {
        return request.action() == EntityReachRequest.Action.PLACE
                ? ActionReach.BLOCK_PLACE_REACH
                : ActionReach.BLOCK_ACTION_REACH;
    }

    private EntityReachResult interact(ServerLevel level, Vec3 origin, EntityReachRequest request) {
        if (!sameDimension(level, request.block().dimension())) {
            return result(level, EntityReachResult.Code.WRONG_DIMENSION, "the block is in another dimension", null,
                    ActionReach.BLOCK_ACTION_REACH);
        }
        BlockPos pos = new BlockPos(request.block().x(), request.block().y(), request.block().z());
        ActionReach.Check reach = ActionReach.block(level, origin, pos, ActionReach.BLOCK_ACTION_REACH);
        if (!reach.passed()) {
            return ActionReach.result(level, reach);
        }
        BlockState state = level.getBlockState(pos);
        if (!BlockInteractSource.isHarmless(state.getBlock())) {
            return result(level, EntityReachResult.Code.ACTION_NOT_POSSIBLE,
                    "only buttons, levers, doors, trapdoors and fence gates may be operated", reach.distance(),
                    ActionReach.BLOCK_ACTION_REACH);
        }
        return ActionReach.result(level, reach);
    }

    /**
     * The stack a place would use, by the same rule the place itself applies: only the main inventory can be a source.
     * An item that a body carries in armour or the off hand is reported missing here instead of being promised and then
     * refused by the place.
     */
    private static ItemStack findItem(BodyRegistry.BodyState body, String requestedItem) {
        if (body.inventory() == null) {
            return ItemStack.EMPTY;
        }
        int slot = BlockPlaceSource.findPlaceableSlot(body.inventory(), requestedItem);
        return slot < 0 ? ItemStack.EMPTY : body.inventory().getItem(slot);
    }

    private static boolean sameDimension(ServerLevel level, String dimension) {
        return level.dimension().identifier().toString().equals(dimension);
    }

    private static EntityReachResult result(ServerLevel level, EntityReachResult.Code code, String detail,
                                            Double distance, double maximumDistance) {
        return result(code, detail, level.dimension().identifier().toString(), distance, maximumDistance);
    }

    private static EntityReachResult result(EntityReachResult.Code code, String detail, String dimension,
                                            Double distance, double maximumDistance) {
        return new EntityReachResult(code, detail, dimension, distance, maximumDistance, System.currentTimeMillis());
    }
}
