package com.rheinmetal.tianshu.mc.mixin;

import com.rheinmetal.tianshu.mc.body.PlayerBodies;
import com.rheinmetal.tianshu.mc.host.PlayerLoginCache;
import net.minecraft.network.Connection;
import net.minecraft.server.PlayerAdvancements;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import com.mojang.authlib.GameProfile;
import net.minecraft.server.players.PlayerList;
import net.minecraft.server.players.GameProfileCache;
import net.minecraft.stats.ServerStatsCounter;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.util.ProblemReporter;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Map;
import java.util.UUID;
import java.util.Optional;

@Mixin(PlayerList.class)
public abstract class PlayerListMixin implements PlayerLoginCache {
    @Shadow @Final private Map<UUID, ServerStatsCounter> stats;
    @Shadow @Final private Map<UUID, PlayerAdvancements> advancements;

    @Redirect(
            method = "placeNewPlayer",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/server/players/GameProfileCache;add(Lcom/mojang/authlib/GameProfile;)V"))
    private void tianshu$cacheOnlineProfile(GameProfileCache resolver, GameProfile profile,
                                            Connection connection, ServerPlayer player,
                                            CommonListenerCookie cookie) {
        // Synthetic body identities are not player accounts and would accumulate in the persistent profile cache.
        if (!PlayerBodies.isBody(player)) {
            resolver.add(profile);
        }
    }

    @Inject(method = "load", at = @At("RETURN"))
    private void tianshu$validateLogin(ServerPlayer player, ProblemReporter reporter,
                                       CallbackInfoReturnable<Optional<ValueInput>> result) {
        if (PlayerBodies.isBody(player)) {
            PlayerBodies.validateLogin(player, result.getReturnValue().orElse(null));
        }
    }

    @Override
    public void tianshu$discardUnregisteredPlayer(UUID id) {
        PlayerList players = (PlayerList) (Object) this;
        if (players.getPlayer(id) != null) {
            return;
        }

        stats.remove(id);
        PlayerAdvancements pending = advancements.remove(id);
        if (pending != null) {
            pending.stopListening();
        }
    }
}
