package com.rheinmetal.tianshu.mc.tool;

import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.entity.EntityActors;
import com.rheinmetal.tianshu.api.game.ActorStatus;
import com.rheinmetal.tianshu.api.game.ActorStatusPort;
import com.rheinmetal.tianshu.mc.body.BodyRegistry;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;

import java.util.concurrent.CompletableFuture;

/** Reads players on the server thread and delegates body status to the registered provider. */
public final class ActorStatusSource implements ActorStatusPort {

    private final MinecraftServer server;
    private final BodyRegistry bodies;

    public ActorStatusSource(MinecraftServer server, BodyRegistry bodies) {
        this.server = server;
        this.bodies = bodies;
    }

    @Override
    public CompletableFuture<ActorStatus> status(ActorRef actor) {
        return bodies.supplyOnServer(() -> {
            if (actor.kind() == ActorRef.Kind.BODY) {
                return EntityActors.actions(actor).status();
            }
            return CompletableFuture.completedFuture(ToolActors.resolve(server, actor)
                    .map(holder -> snapshot(actor, holder.living()))
                    .orElseGet(() -> ActorStatus.failure("the player is not online")));
        }).thenCompose(result -> result);
    }

    /** Read a live carrier on the server thread. The owning provider decides which entity to expose. */
    public static ActorStatus snapshot(ActorRef actor, LivingEntity living) {
        Identifier dimension = living.level().dimension().identifier();
        return new ActorStatus(
                actor.id(),
                actor.kind().name(),
                dimension.toString(),
                living.getX(), living.getY(), living.getZ(),
                living.getYRot(), living.getXRot(),
                living.getHealth(), living.getMaxHealth(),
                hungerOf(living), saturationOf(living),
                living.getAirSupply(),
                living.isOnFire(), living.isInWater(),
                living.isAlive(),
                gameModeOf(living),
                motionOf(living),
                "read");
    }

    /** Hunger is a player concept; a carrier that is not a player reports full, which is what "no hunger" means. */
    private static int hungerOf(LivingEntity living) {
        return living instanceof ServerPlayer player ? player.getFoodData().getFoodLevel() : 20;
    }

    private static float saturationOf(LivingEntity living) {
        return living instanceof ServerPlayer player ? player.getFoodData().getSaturationLevel() : 0.0F;
    }

    private static String gameModeOf(LivingEntity living) {
        return living instanceof ServerPlayer player ? player.gameMode.getGameModeForPlayer().getName() : "";
    }

    /**
     * What the body is actually doing: the movement it carries, whether it is standing on something, whether the last
     * step was blocked, and whether it is riding or gliding.
     *
     * <p>The driver asks because it cannot see any of this: a body pressed against a wall and a body walking freely
     * report the same position change of zero, and only {@code blocked} tells them apart.</p>
     */
    private static com.rheinmetal.tianshu.api.game.ActorMotion motionOf(LivingEntity living) {
        var velocity = living.getDeltaMovement();
        return new com.rheinmetal.tianshu.api.game.ActorMotion(
                velocity.x, velocity.y, velocity.z,
                living.onGround(), living.horizontalCollision,
                living.isPassenger(), living.isFallFlying());
    }
}
