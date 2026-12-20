package com.rheinmetal.tianshu.mc.body;

import com.rheinmetal.tianshu.api.entity.ActionOutcome;
import com.rheinmetal.tianshu.api.entity.ActionResult;
import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.entity.EntityUsePort;
import com.rheinmetal.tianshu.api.tool.ToolError;
import com.rheinmetal.tianshu.api.tool.ToolException;
import com.rheinmetal.tianshu.mc.tool.ActionReports;
import com.rheinmetal.tianshu.mc.tool.ToolActors;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Entity interaction through the action player: {@code interactOn} with the active item, or an empty hand.
 *
 * <p>Covers feeding, taming, leashing and trading, which are all the same vanilla entry point. Riding is not
 * included: a passenger body needs its own control path, which this port does not model.</p>
 */
public final class AgentEntityUseSource implements EntityUsePort {

    private static final double REACH_SQUARED = 36.0;

    private final BodyRegistry bodies;

    public AgentEntityUseSource(BodyRegistry bodies) {
        this.bodies = bodies;
    }

    @Override
    public CompletableFuture<ActionResult> useOn(ActorRef actor, String entityId) {
        return bodies.supplyOnServer(() -> useNow(actor, entityId));
    }

    private ActionResult useNow(ActorRef actor, String entityId) {
        BodyRegistry.BodyState body = bodies.state(actor.id()).orElse(null);
        if (body == null || !body.loaded()) {
            return ActionResult.rejected("the agent body is not present");
        }
        UUID id = uuid(entityId);
        if (id == null) {
            throw new ToolException(ToolError.INVALID_ARGS, "that is not an entity id");
        }
        Entity target = body.level().getEntity(id);
        if (target == null || target.isRemoved()) {
            return ActionResult.rejected("the target entity is not present");
        }
        if (target.getUUID().equals(body.id())) {
            return ActionResult.rejected("a body cannot use itself");
        }
        if (body.position().distanceToSqr(target.position()) > REACH_SQUARED) {
            return ActionResult.rejected("the target is out of reach");
        }
        int slot = bodies.activeSlot(body.id().toString());
        ActionReports.Capture before = ActionReports.capture(actor,
                ToolActors.resolve(body.level().getServer(), actor).orElse(null));
        ActionContext context = ActionContext.hand(actor, bodies, slot).orElse(null);
        if (context == null) {
            return ActionResult.rejected("the agent body is not present");
        }
        Player player = context.player();
        InteractionResult outcome;
        try (context) {
            try {
                // Vanilla takes a hit relative to the target's origin; a body reaches the box centre, like a UUID-only
                // request does.
                outcome = player.interactOn(target, InteractionHand.MAIN_HAND,
                        target.getBoundingBox().getCenter().subtract(target.position()));
            } finally {
                context.commit();
            }
        }
        String type = target.getType().toString();
        ActionOutcome result = outcome.consumesAction() ? ActionOutcome.DONE : ActionOutcome.NO_EFFECT;
        String detail = outcome.consumesAction() ? "used on " + type : "nothing happened on " + type;
        return new ActionResult(result, detail, ActionReports.exactAfter(actor,
                ToolActors.resolve(body.level().getServer(), actor).orElse(null), before, result, detail));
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
}
