package com.rheinmetal.tianshu.mc.tool;

import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.entity.EntityActions;
import com.rheinmetal.tianshu.api.entity.EntityActors;
import com.rheinmetal.tianshu.api.game.ActorStatus;
import com.rheinmetal.tianshu.api.game.ActorStatusPort;
import com.rheinmetal.tianshu.api.tool.ToolError;
import com.rheinmetal.tianshu.api.tool.ToolException;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;

import java.util.concurrent.CompletableFuture;

/** Reads players on the server thread and delegates body status to the registered provider. */
public final class ActorStatusSource implements ActorStatusPort {

    private final MinecraftServer server;

    public ActorStatusSource(MinecraftServer server) {
        this.server = server;
    }

    @Override
    public CompletableFuture<ActorStatus> status(ActorRef actor) {
        return CompletableFuture.supplyAsync(() -> {
            if (actor.kind() == ActorRef.Kind.BODY) {
                return EntityActors.actions(actor.id())
                        .flatMap(EntityActions::status)
                        .map(port -> port.status(actor))
                        .orElseGet(() -> CompletableFuture.failedFuture(new ToolException(ToolError.UNAVAILABLE,
                                "no status handler for this body")));
            }
            return CompletableFuture.completedFuture(ToolActors.resolve(server, actor)
                    .map(holder -> snapshot(actor, holder.living()))
                    .orElseGet(() -> ActorStatus.failure("the player is not online")));
        }, server).thenCompose(result -> result);
    }

    /** Read a live carrier on the server thread. The owning provider decides which entity to expose. */
    public static ActorStatus snapshot(ActorRef actor, LivingEntity living) {
        ResourceLocation dimension = living.level().dimension().location();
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
